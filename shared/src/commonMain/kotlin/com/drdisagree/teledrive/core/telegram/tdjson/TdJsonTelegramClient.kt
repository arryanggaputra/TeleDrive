package com.drdisagree.teledrive.core.telegram.tdjson

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.common.runCatchingCancellable
import com.drdisagree.teledrive.core.dispatchers.ioDispatcher
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.io.deleteRecursively
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.pathOf
import com.drdisagree.teledrive.core.io.readBytes
import com.drdisagree.teledrive.core.io.toHex
import com.drdisagree.teledrive.core.telegram.CodeDeliveryChannel
import com.drdisagree.teledrive.core.telegram.MessageChange
import com.drdisagree.teledrive.core.telegram.OwnWrites
import com.drdisagree.teledrive.core.telegram.RemoteDocument
import com.drdisagree.teledrive.core.telegram.RemoteDocumentPage
import com.drdisagree.teledrive.core.telegram.StorageChannel
import com.drdisagree.teledrive.core.telegram.TdlibDatabaseKeyProvider
import com.drdisagree.teledrive.core.telegram.TelegramAuthState
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramConnectionState
import com.drdisagree.teledrive.core.telegram.TelegramCredentials
import com.drdisagree.teledrive.core.telegram.TelegramDownloadEvent
import com.drdisagree.teledrive.core.telegram.TelegramException
import com.drdisagree.teledrive.core.telegram.TelegramFileInfo
import com.drdisagree.teledrive.core.telegram.TelegramLimits
import com.drdisagree.teledrive.core.telegram.TelegramPacer
import com.drdisagree.teledrive.core.telegram.TelegramProxy
import com.drdisagree.teledrive.core.telegram.TelegramProxyType
import com.drdisagree.teledrive.core.telegram.TelegramUploadEvent
import com.drdisagree.teledrive.core.telegram.TelegramUser
import com.drdisagree.teledrive.domain.model.Country
import com.drdisagree.teledrive.domain.model.LinkMetadata
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** What TDLib reports to Telegram about this install; shown in the account's active sessions. */
data class TdDeviceInfo(
    val deviceModel: String,
    val systemVersion: String,
    val applicationVersion: String,
    val languageCode: String
)

/**
 * TDLib through its JSON interface, for platforms without TDLib's Java bindings (iOS).
 *
 * Twin of the Android TdLibTelegramClient and the DesktopTelegramClient: a behavior change made to
 * one belongs in the others. Requests are written so they parse on TDLib 1.8.56 through 1.8.66,
 * whose proxy and document schemas differ; see [proxyFields] and [documentContent].
 */
class TdJsonTelegramClient(
    private val transport: TdJsonTransport,
    private val storagePaths: AppStoragePaths,
    private val databaseKeyProvider: TdlibDatabaseKeyProvider,
    private val pacer: TelegramPacer,
    private val device: TdDeviceInfo
) : TelegramClient {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val clientMutex = Mutex()

    @Volatile
    private var client: Int? = null

    @Volatile
    private var credentials: TelegramCredentials? = null

    @Volatile
    private var parametersReady = false

    @Volatile
    private var databaseDropped = false

    @Volatile
    private var nestedDocumentSchema: Boolean? = null

    private val _authState = MutableStateFlow<TelegramAuthState>(TelegramAuthState.Uninitialized)
    override val authState: StateFlow<TelegramAuthState> = _authState.asStateFlow()

    private val _sessionRevoked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val sessionRevoked: Flow<Unit> = _sessionRevoked.asSharedFlow()

    @Volatile
    private var signingOut = false

    private val _connectionState = MutableStateFlow(TelegramConnectionState.CONNECTING)
    override val connectionState: StateFlow<TelegramConnectionState> =
        _connectionState.asStateFlow()

    private val updates = MutableSharedFlow<TdObject>(
        extraBufferCapacity = 4096,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val ownWrites = OwnWrites()

    private val pendingLock = SynchronizedObject()
    private val pending = mutableMapOf<String, CompletableDeferred<TdObject>>()
    private val nextExtra = atomic(0L)
    private var receiveLoop: Job? = null

    override suspend fun start(credentials: TelegramCredentials) {
        clientMutex.withLock {
            this.credentials = credentials
            val failed = _authState.value is TelegramAuthState.Failed
            if (client == null || failed || _authState.value == TelegramAuthState.Closed) {
                if (failed) {
                    client?.let { stale -> fireAndForget(stale, td("close")) }
                    client = null
                }
                _authState.value = TelegramAuthState.Initializing
                parametersReady = false
                client = createClient()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun createClient(): Int {
        if (receiveLoop == null) {
            runCatching { transport.execute(td("setLogVerbosityLevel") { put("new_verbosity_level", 1) }.toString()) }
            // td_receive must be called from a single thread, so the loop owns one.
            receiveLoop = scope.launch(ioDispatcher.limitedParallelism(1)) {
                while (isActive) {
                    val text = runCatching { transport.receive(RECEIVE_TIMEOUT_SECONDS) }
                        .onFailure { SafeLog.e(TAG, "TDLib receive failed", it) }
                        .getOrNull() ?: continue
                    runCatching { dispatch(text) }
                        .onFailure { SafeLog.e(TAG, "Update handler error", it) }
                }
            }
        }
        val created = transport.createClientId()
        // A TDLib instance only starts once it gets its first request.
        fireAndForget(created, td("getOption") { put("name", "version") })
        return created
    }

    private fun dispatch(text: String) {
        val received = TdObject.parse(text) ?: return
        val extra = received.stringOrNull("@extra")
        if (extra != null) {
            val waiter = synchronized(pendingLock) { pending.remove(extra) }
            if (waiter != null) {
                waiter.complete(received)
                return
            }
        }
        handleUpdate(received.int("@client_id"), received)
    }

    private fun handleUpdate(generation: Int, update: TdObject) {
        if (update.type == "updateMessageSendSucceeded") {
            val message = update["message"]
            if (message != null) {
                ownWrites.wroteCaption(message.long("id"), message["content"]?.captionText().orEmpty())
            }
        }
        updates.tryEmit(update)
        when (update.type) {
            "updateAuthorizationState" -> update["authorization_state"]?.let {
                handleAuthorizationState(generation, it)
            }

            "updateConnectionState" -> if (generation == client) {
                _connectionState.value = when (update["state"]?.type) {
                    "connectionStateWaitingForNetwork" -> TelegramConnectionState.WAITING_FOR_NETWORK
                    "connectionStateConnecting",
                    "connectionStateConnectingToProxy" -> TelegramConnectionState.CONNECTING

                    "connectionStateUpdating" -> TelegramConnectionState.UPDATING
                    else -> TelegramConnectionState.READY
                }
            }
        }
    }

    private fun handleAuthorizationState(generation: Int, state: TdObject) {
        SafeLog.d(TAG, "Auth state ${state.type} gen=$generation/$client")
        when (state.type) {
            "authorizationStateWaitTdlibParameters" -> scope.launch { sendTdlibParameters() }

            "authorizationStateWaitPhoneNumber" ->
                _authState.value = TelegramAuthState.WaitingForPhoneNumber

            "authorizationStateWaitCode" -> {
                val info = state["code_info"]
                val type = info?.get("type")
                _authState.value = TelegramAuthState.WaitingForCode(
                    phoneNumber = info?.string("phone_number").orEmpty(),
                    channel = type.toChannel(),
                    codeLength = type.codeLength(),
                    resendTimeoutSeconds = info?.int("timeout") ?: 0
                )
            }

            "authorizationStateWaitOtherDeviceConfirmation" -> {
                SafeLog.d(TAG, "QR login token refreshed")
                _authState.value = TelegramAuthState.WaitingForQrScan(state.string("link"))
            }

            "authorizationStateWaitEmailAddress" ->
                _authState.value = TelegramAuthState.WaitingForEmailAddress

            "authorizationStateWaitEmailCode" -> {
                val info = state["code_info"]
                _authState.value = TelegramAuthState.WaitingForEmailCode(
                    emailPattern = info?.string("email_address_pattern").orEmpty(),
                    codeLength = info?.int("length")?.takeIf { it > 0 }
                )
            }

            "authorizationStateWaitPassword" ->
                _authState.value = TelegramAuthState.WaitingForPassword(
                    state.string("password_hint").takeIf { it.isNotEmpty() }
                )

            "authorizationStateWaitRegistration" ->
                _authState.value = TelegramAuthState.RegistrationRequired

            "authorizationStateReady" -> {
                signingOut = false
                _authState.value = TelegramAuthState.Ready
            }

            "authorizationStateLoggingOut" -> {
                if (!signingOut) _sessionRevoked.tryEmit(Unit)
                _authState.value = TelegramAuthState.LoggingOut
            }

            "authorizationStateClosing" -> _authState.value = TelegramAuthState.Initializing

            "authorizationStateClosed" -> {
                if (generation == client) {
                    client = null
                    parametersReady = false
                    _authState.value = TelegramAuthState.Closed
                }
            }

            else -> SafeLog.w(TAG, "Unhandled authorization state: ${state.type}")
        }
    }

    private suspend fun sendTdlibParameters() {
        val creds = credentials ?: return
        var activeClient = client
        var waitedMs = 0
        while (activeClient == null && waitedMs < CLIENT_WAIT_LIMIT_MS) {
            delay(CLIENT_WAIT_STEP_MS.milliseconds)
            waitedMs += CLIENT_WAIT_STEP_MS.toInt()
            activeClient = client
        }
        if (activeClient == null) {
            _authState.value = TelegramAuthState.Failed("Telegram client did not start")
            return
        }
        val base = tdlibDir()
        val parameters = td("setTdlibParameters") {
            put("use_test_dc", false)
            put("database_directory", (base / "db").toString())
            put("files_directory", (base / "files").toString())
            putBytes("database_encryption_key", databaseKeyProvider.databaseKey())
            put("use_file_database", true)
            put("use_chat_info_database", true)
            put("use_message_database", true)
            put("use_secret_chats", false)
            put("api_id", creds.apiId)
            put("api_hash", creds.apiHash)
            put("system_language_code", device.languageCode)
            put("device_model", device.deviceModel)
            put("system_version", device.systemVersion)
            put("application_version", device.applicationVersion)
        }
        try {
            sendVia(activeClient, parameters)
            parametersReady = true
        } catch (e: TelegramException) {
            SafeLog.e(TAG, "SetTdlibParameters failed: ${e.code}")
            if (e.code == WRONG_DATABASE_KEY_CODE && !databaseDropped) {
                databaseDropped = true
                SafeLog.w(TAG, "Dropping a session database this device cannot open")
                base.deleteRecursively()
                scope.launch { sendTdlibParameters() }
            } else {
                _authState.value = TelegramAuthState.Failed(e.message)
            }
        }
    }

    /**
     * TDLib answers a queued request only when it reconnects, which can be never, so every request
     * has a deadline.
     */
    private suspend fun send(request: JsonObject): TdObject {
        val activeClient = client ?: throw TelegramException(500, "Telegram client not started")
        return sendVia(activeClient, request)
    }

    private suspend fun sendVia(target: Int, request: JsonObject): TdObject {
        val extra = nextExtra.incrementAndGet().toString()
        val waiter = CompletableDeferred<TdObject>()
        synchronized(pendingLock) { pending[extra] = waiter }
        val name = request["@type"]?.let { (it as? JsonPrimitive)?.content } ?: "request"
        val result = try {
            transport.send(target, JsonObject(request + ("@extra" to JsonPrimitive(extra))).toString())
            withTimeoutOrNull(REQUEST_TIMEOUT_MS.milliseconds) { waiter.await() }
        } finally {
            synchronized(pendingLock) { pending.remove(extra) }
        } ?: throw TelegramException(REQUEST_TIMEOUT_CODE, "Telegram did not answer $name")
            .also { SafeLog.w(TAG, "Request timed out: $name") }
        if (result.type == "error") {
            throw TelegramException.from(result.int("code"), result.string("message"))
        }
        return result
    }

    /** For cleanup paths that cannot wait: the answer is read as an update and dropped. */
    private fun fireAndForget(target: Int, request: JsonObject) {
        runCatching { transport.send(target, request.toString()) }
    }

    override suspend fun countries(): List<Country> =
        send(td("getCountries")).objects("countries")
            .filterNot { it.bool("is_hidden") }
            .flatMap { info ->
                info.strings("calling_codes").map { code ->
                    Country(
                        isoCode = info.string("country_code"),
                        name = info.string("name"),
                        callingCode = code
                    )
                }
            }
            .sortedBy { it.name }

    override suspend fun detectedCountryCode(): String? =
        send(td("getCountryCode")).string("text").takeIf { it.isNotBlank() }

    override suspend fun submitPhoneNumber(phoneNumber: String) {
        send(td("setAuthenticationPhoneNumber") {
            put("phone_number", phoneNumber)
            put("settings", td("phoneNumberAuthenticationSettings"))
        })
    }

    override suspend fun requestQrCodeAuthentication() {
        send(td("requestQrCodeAuthentication") { put("other_user_ids", JsonArray(emptyList())) })
    }

    override suspend fun restartAuthentication() {
        val current = credentials ?: return
        runCatching { send(td("close")) }
        withTimeoutOrNull(CLOSE_WAIT_LIMIT_MS.milliseconds) {
            _authState.first { it == TelegramAuthState.Closed }
        }
        clientMutex.withLock {
            client = null
            parametersReady = false
        }
        tdlibDir().deleteRecursively()
        start(current)
    }

    override suspend fun submitEmailAddress(email: String) {
        send(td("setAuthenticationEmailAddress") { put("email_address", email) })
    }

    override suspend fun submitEmailCode(code: String) {
        send(td("checkAuthenticationEmailCode") {
            put("code", td("emailAddressAuthenticationCode") { put("code", code) })
        })
    }

    override suspend fun submitCode(code: String) {
        send(td("checkAuthenticationCode") { put("code", code) })
    }

    override suspend fun submitPassword(password: String) {
        send(td("checkAuthenticationPassword") { put("password", password) })
    }

    override suspend fun resendCode() {
        send(td("resendAuthenticationCode"))
    }

    /**
     * Signing out is local: a client that never started or a silent server must not leave the
     * account stuck.
     */
    override suspend fun logout() {
        signingOut = true
        runCatching { send(td("logOut")) }
            .onFailure { SafeLog.w(TAG, "Remote sign out failed, dropping session locally") }
        runCatching { send(td("close")) }
        withTimeoutOrNull(CLOSE_WAIT_LIMIT_MS.milliseconds) {
            _authState.first { it == TelegramAuthState.Closed }
        }
        clientMutex.withLock {
            client = null
            credentials = null
            _authState.value = TelegramAuthState.Closed
        }
        tdlibDir().deleteRecursively()
    }

    override suspend fun getCurrentUser(): TelegramUser {
        val user = send(td("getMe"))
        val usernames = user["usernames"]
        return TelegramUser(
            id = user.long("id"),
            firstName = user.string("first_name"),
            lastName = user.string("last_name"),
            username = usernames?.string("editable_username")?.takeIf { it.isNotEmpty() }
                ?: usernames?.strings("active_usernames")?.firstOrNull(),
            phoneNumber = user.string("phone_number"),
            isPremium = user.bool("is_premium")
        )
    }

    private val storageChatMutex = Mutex()

    /** Replaces every TDLib proxy, so one removed here cannot keep being used. */
    override suspend fun applyProxy(proxy: TelegramProxy?) {
        if (client == null) return
        awaitAuthorizedOrParameters()
        runCatching {
            send(td("getProxies")).objects("proxies").forEach { existing ->
                send(td("removeProxy") { put("proxy_id", existing.int("id")) })
            }
        }
        if (proxy == null) {
            runCatching { send(td("disableProxy")) }
            return
        }
        send(td("addProxy") {
            proxyFields(proxy)
            put("enable", true)
            put("comment", "")
        })
    }

    override suspend fun testProxy(proxy: TelegramProxy) {
        val request = td("testProxy") {
            proxyFields(proxy)
            put("dc_id", PROXY_TEST_DC)
            put("timeout", PROXY_TEST_TIMEOUT_SECONDS)
        }
        val active = client?.takeIf { parametersReady } ?: throw TelegramException(
            PROXY_NEEDS_CLIENT_CODE,
            "Telegram is not initialized yet"
        )
        awaitAuthorizedOrParameters()
        sendVia(active, request)
    }

    /**
     * TDLib 1.8.56 takes server, port and type on the request itself; later versions nest them in
     * a proxy object. Each version ignores the other's fields, so both are sent.
     */
    private fun kotlinx.serialization.json.JsonObjectBuilder.proxyFields(proxy: TelegramProxy) {
        val type = proxy.toTdType()
        put("server", proxy.host)
        put("port", proxy.port)
        put("type", type)
        put("proxy", td("proxy") {
            put("server", proxy.host)
            put("port", proxy.port)
            put("type", type)
        })
    }

    /**
     * TDLib keeps its existing sockets; re-declaring the network type forces them through the new
     * route.
     */
    override suspend fun reconnect() {
        if (client == null || !parametersReady) return
        runCatching { send(td("setNetworkType") { put("type", td("networkTypeOther")) }) }
            .onFailure { SafeLog.w(TAG, "Could not force a reconnect", it) }
    }

    private fun TelegramProxy.toTdType(): JsonObject = when (type) {
        TelegramProxyType.SOCKS5 -> td("proxyTypeSocks5") {
            put("username", username.orEmpty())
            put("password", password.orEmpty())
        }

        TelegramProxyType.MTPROTO -> td("proxyTypeMtproto") {
            put("secret", mtprotoSecret(secret.orEmpty()))
        }

        TelegramProxyType.HTTP -> td("proxyTypeHttp") {
            put("username", username.orEmpty())
            put("password", password.orEmpty())
            put("http_only", false)
        }
    }

    /**
     * Shared links carry base64url secrets while TDLib expects hex, so anything not hex is
     * re-encoded.
     */
    private fun mtprotoSecret(raw: String): String {
        val secret = raw.trim()
        val isHex = secret.isNotEmpty() &&
                secret.length % 2 == 0 &&
                secret.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
        if (isHex) return secret.lowercase()
        return runCatching {
            Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(secret).toHex()
        }.getOrDefault(secret)
    }

    /**
     * Proxy calls are accepted before sign in, since without a route there is nothing to sign in
     * through.
     */
    private suspend fun awaitAuthorizedOrParameters() {
        if (_authState.value == TelegramAuthState.Ready) return
        withTimeoutOrNull(PROXY_READY_WAIT_MS.milliseconds) {
            authState.first { it != TelegramAuthState.Initializing }
        }
    }

    override suspend fun getLimits(): TelegramLimits =
        TelegramLimits.forPremium(getCurrentUser().isPremium)

    override suspend fun ensureStorageChat(knownChatId: Long?): Long =
        storageChatMutex.withLock {
            awaitAuthorized()
            knownChatId?.let { candidate ->
                if (isStorageChat(candidate)) {
                    runCatchingCancellable {
                        val chat = getChat(candidate)
                        SafeLog.d(TAG, "Using drive '${chat.string("title")}' #$candidate")
                    }
                    return@withLock candidate
                }
            }
            repeat(DISCOVERY_ATTEMPTS) { attempt ->
                findStorageChat()?.let { return@withLock it }
                if (attempt < DISCOVERY_ATTEMPTS - 1) delay(DISCOVERY_RETRY_MS.milliseconds)
            }
            val chat = createChannel(STORAGE_CHAT_TITLE)
            SafeLog.d(TAG, "Created a new storage channel")
            chat.long("id")
        }

    override suspend fun createStorageChannel(label: String): StorageChannel {
        awaitAuthorized()
        val title = driveTitle(label)
        val chat = createChannel(title)
        SafeLog.d(TAG, "Created an additional storage channel")
        return StorageChannel(chatId = chat.long("id"), title = title, documentCount = 0)
    }

    private suspend fun createChannel(title: String): TdObject = send(td("createNewSupergroupChat") {
        put("title", title)
        put("is_forum", false)
        put("is_channel", true)
        put("description", STORAGE_CHAT_MARKER)
        put("location", JsonNull)
        put("message_auto_delete_time", 0)
        put("for_import", false)
    })

    override suspend fun editDocument(
        chatId: Long,
        messageId: Long,
        localPath: String,
        caption: String
    ): RemoteDocument {
        awaitAuthorized()
        val edited = paced {
            withDocumentSchema { nested ->
                send(td("editMessageMedia") {
                    put("chat_id", chatId)
                    put("message_id", messageId)
                    put("reply_markup", JsonNull)
                    put("input_message_content", documentContent(nested, localFile(localPath), null, true, caption))
                })
            }
        }
        return edited.toRemoteDocument()
            ?: throw TelegramException(500, "Edited message is not a document")
    }

    override suspend fun linkPreview(url: String, withImage: Boolean): LinkMetadata? = runCatching {
        awaitAuthorized()
        val preview = send(td("getLinkPreview") {
            put("text", formattedText(url))
            put("link_preview_options", JsonNull)
        })
        LinkMetadata(
            url = url,
            siteName = preview.string("site_name").takeIf { it.isNotEmpty() },
            title = preview.string("title").takeIf { it.isNotEmpty() },
            description = preview["description"]?.string("text")?.takeIf { it.isNotEmpty() },
            imagePath = if (withImage) previewImagePath(preview) else null
        )
    }.getOrNull()

    private suspend fun previewImagePath(preview: TdObject): String? {
        val type = preview["type"] ?: return null
        val photo = when (type.type) {
            "linkPreviewTypeArticle", "linkPreviewTypePhoto" -> type["photo"]
            else -> null
        } ?: return null
        val size = photo.objects("sizes").lastOrNull()?.get("photo") ?: return null
        val local = size["local"]
        if (local?.bool("is_downloading_completed") == true) return local.string("path")
        val file = downloadFile(size.int("id"), PREVIEW_PRIORITY, synchronous = true)
        return file["local"]?.string("path")?.takeIf { it.isNotEmpty() }
    }

    override suspend fun renameStorageChannel(chatId: Long, label: String): String {
        awaitAuthorized()
        val title = driveTitle(label)
        send(td("setChatTitle") {
            put("chat_id", chatId)
            put("title", title)
        })
        return title
    }

    override suspend fun setChannelPhoto(chatId: Long, path: String?): String? {
        awaitAuthorized()
        val before = getChat(chatId)["photo"]?.get("small")?.int("id")
        send(td("setChatPhoto") {
            put("chat_id", chatId)
            if (path != null) {
                put("photo", td("inputChatPhotoStatic") { put("photo", localFile(path)) })
            }
        })
        if (path == null) return null
        val changed = withTimeoutOrNull(PHOTO_UPDATE_WAIT_MS.milliseconds) {
            while (getChat(chatId)["photo"]?.get("small")?.int("id") == before) {
                delay(PHOTO_UPDATE_POLL_MS.milliseconds)
            }
            true
        } ?: false
        return if (changed) fetchChannelPhoto(chatId) else null
    }

    override suspend fun fetchChannelPhoto(chatId: Long): String? {
        awaitAuthorized()
        val chat = getChat(chatId)
        val photo = chat["photo"]?.get("small") ?: return null
        photo["local"]?.string("path")?.takeIf { it.isNotEmpty() && pathOf(it).exists() }
            ?.let { return it }
        val downloaded = downloadFile(photo.int("id"), PHOTO_PRIORITY, synchronous = true)
        return downloaded["local"]?.string("path")?.takeIf { it.isNotEmpty() && pathOf(it).exists() }
    }

    override suspend fun chatExists(chatId: Long): Boolean? = try {
        awaitAuthorized()
        val chat = getChat(chatId)
        val type = chat["type"]?.takeIf { it.type == "chatTypeSupergroup" }
        if (type == null) {
            true
        } else {
            val supergroupId = type.long("supergroup_id")
            val status = getSupergroup(supergroupId)["status"]?.type
            if (status == "chatMemberStatusLeft" || status == "chatMemberStatusBanned") {
                false
            } else {
                getSupergroupFullInfo(supergroupId)
                true
            }
        }
    } catch (e: TelegramException) {
        if (e.code == 400) false else null
    }

    override suspend fun deleteStorageChannel(chatId: Long) {
        awaitAuthorized()
        send(td("deleteChat") { put("chat_id", chatId) })
        SafeLog.d(TAG, "Deleted a storage channel")
    }

    private fun driveTitle(label: String): String {
        val trimmed = label.trim()
            .removePrefix(STORAGE_CHAT_TITLE)
            .trim()
            .take(MAX_LABEL_LENGTH)
        return if (trimmed.isEmpty()) STORAGE_CHAT_TITLE else "$STORAGE_CHAT_TITLE $trimmed"
    }

    private fun isDriveTitle(title: String): Boolean =
        title == STORAGE_CHAT_TITLE || title.startsWith("$STORAGE_CHAT_TITLE ")

    private suspend fun awaitAuthorized() {
        if (_authState.value == TelegramAuthState.Ready) return
        withTimeoutOrNull(AUTH_WAIT_MS.milliseconds) {
            authState.first { it == TelegramAuthState.Ready }
        }
    }

    /**
     * Also adopts an own private channel with the drive title whose description never took, and
     * writes the marker back.
     */
    override suspend fun listStorageChannels(knownChatIds: List<Long>): List<StorageChannel> {
        awaitAuthorized()

        val known = validateCandidates(knownChatIds.toSet())
        val knownIds = known.map { it.chatId }.toSet()

        val candidates = LinkedHashSet<Long>()
        runCatchingCancellable { searchChatsOnServer() }.getOrNull()?.forEach { candidates.add(it) }
        for (chatList in CHAT_LISTS) {
            loadEveryChat(chatList)
            runCatchingCancellable { getChats(chatList) }.getOrNull()?.forEach { candidates.add(it) }
        }
        val discovered = validateCandidates(
            candidates.filterNot { it in knownIds }.toSet()
        )
        return (known + discovered)
            .sortedByDescending { it.documentCount }
            .also { found ->
                SafeLog.d(TAG, "Discovered ${found.size} drives, ${known.size} already known")
            }
    }

    private suspend fun validateCandidates(candidates: Set<Long>): List<StorageChannel> =
        candidates.mapNotNull { chatId ->
            runCatchingCancellable {
                val chat = getChat(chatId)
                val type = chat["type"]?.takeIf { it.type == "chatTypeSupergroup" }
                    ?: return@runCatchingCancellable null
                val title = chat.string("title")
                if (!type.bool("is_channel")) return@runCatchingCancellable null
                val supergroupId = type.long("supergroup_id")
                if (!isOwnPrivateChannel(supergroupId)) return@runCatchingCancellable null
                if (!isDriveTitle(title) && !hasStorageMarker(supergroupId)) {
                    return@runCatchingCancellable null
                }
                StorageChannel(
                    chatId = chatId,
                    title = title,
                    photoPath = chat["photo"]?.get("small")?.get("local")?.string("path")
                        ?.takeIf { it.isNotEmpty() },
                    documentCount = documentCount(chatId)
                )
            }.getOrNull()
        }

    /** User files only: the folder state and key backup documents are not counted. */
    private suspend fun documentCount(chatId: Long): Int = runCatchingCancellable {
        val total = searchCount(chatId, "")
        val internal = INTERNAL_DOCUMENT_NAMES.sumOf { name -> searchCount(chatId, name) }
        (total - internal).coerceAtLeast(0)
    }.getOrDefault(0)

    private suspend fun searchCount(chatId: Long, query: String): Int =
        searchChatMessages(chatId, query, 0L, 1, td("searchMessagesFilterDocument")).int("total_count")

    private suspend fun isStorageChat(chatId: Long): Boolean = runCatchingCancellable {
        val chat = getChat(chatId)
        SafeLog.d(TAG, "Validating stored storage chat")
        val type = chat["type"]?.takeIf { it.type == "chatTypeSupergroup" }
            ?: return@runCatchingCancellable false
        if (!type.bool("is_channel")) return@runCatchingCancellable false
        val supergroupId = type.long("supergroup_id")
        val description = getSupergroupFullInfo(supergroupId).string("description")
        if (description.contains(STORAGE_CHAT_MARKER)) return@runCatchingCancellable true
        if (!isDriveTitle(chat.string("title"))) return@runCatchingCancellable false
        if (!isOwnPrivateChannel(supergroupId)) return@runCatchingCancellable false
        writeMarker(chatId, description)
        true
    }.onFailure { SafeLog.d(TAG, "Stored storage chat rejected: ${it.message}") }
        .getOrDefault(false)

    private suspend fun isOwnPrivateChannel(supergroupId: Long): Boolean = runCatchingCancellable {
        val supergroup = getSupergroup(supergroupId)
        supergroup["status"]?.type == "chatMemberStatusCreator" &&
                supergroup["usernames"]?.strings("active_usernames").isNullOrEmpty()
    }.getOrDefault(false)

    private suspend fun writeMarker(chatId: Long, description: String) {
        if (description.contains(STORAGE_CHAT_MARKER)) return
        val updated = if (description.isBlank()) {
            STORAGE_CHAT_MARKER
        } else {
            description + MARKER_SEPARATOR + STORAGE_CHAT_MARKER
        }
        runCatchingCancellable {
            send(td("setChatDescription") {
                put("chat_id", chatId)
                put("description", updated)
            })
        }
            .onSuccess { SafeLog.d(TAG, "Restored storage marker on existing channel") }
            .onFailure { SafeLog.w(TAG, "Could not restore storage marker", it) }
    }

    /**
     * Server search finds the channel before the local chat list has synced, as happens right after
     * sign in.
     */
    private suspend fun findStorageChat(): Long? {
        val candidates = LinkedHashSet<Long>()

        runCatchingCancellable { searchChatsOnServer() }
            .onFailure { SafeLog.d(TAG, "Server chat search failed: ${it.message}") }
            .getOrNull()?.forEach { candidates.add(it) }
        runCatchingCancellable {
            send(td("searchChats") {
                put("query", STORAGE_CHAT_TITLE)
                put("limit", CHAT_SEARCH_LIMIT)
            }).longs("chat_ids")
        }
            .onFailure { SafeLog.d(TAG, "Local chat search failed: ${it.message}") }
            .getOrNull()?.forEach { candidates.add(it) }

        matchStorageChat(candidates)?.let { return it }

        for (chatList in CHAT_LISTS) {
            loadEveryChat(chatList)
            runCatchingCancellable { getChats(chatList) }
                .onFailure { SafeLog.d(TAG, "Chat list read failed: ${it.message}") }
                .getOrNull()?.forEach { candidates.add(it) }
        }
        SafeLog.d(TAG, "Storage chat scan checked ${candidates.size} chats")
        return matchStorageChat(candidates) ?: adoptStorageChat(candidates)
    }

    /**
     * Filtering by title first keeps full info requests to a handful, instead of hundreds that
     * would trip flood limits.
     */
    private suspend fun matchStorageChat(chatIds: Collection<Long>): Long? {
        val titled = chatIds.mapNotNull { chatId ->
            runCatchingCancellable {
                val chat = getChat(chatId)
                val type = chat["type"]?.takeIf { it.type == "chatTypeSupergroup" }
                    ?: return@runCatchingCancellable null
                if (!type.bool("is_channel") || chat.string("title") != STORAGE_CHAT_TITLE) {
                    null
                } else {
                    chatId to type.long("supergroup_id")
                }
            }.getOrNull()
        }
        if (titled.isEmpty()) return null
        SafeLog.d(TAG, "Found ${titled.size} channels named like the drive")

        val marked = titled.filter { (_, supergroupId) -> hasStorageMarker(supergroupId) }
        val usable = marked.ifEmpty {
            titled.filter { (_, supergroupId) -> isOwnPrivateChannel(supergroupId) }
        }
        val chosen = usable.minByOrNull { it.second } ?: return null
        if (marked.isEmpty()) {
            val fullInfo = runCatchingCancellable { getSupergroupFullInfo(chosen.second) }.getOrNull()
            writeMarker(chosen.first, fullInfo?.string("description").orEmpty())
        }
        return chosen.first
    }

    private suspend fun hasStorageMarker(supergroupId: Long): Boolean = runCatchingCancellable {
        getSupergroupFullInfo(supergroupId).string("description").contains(STORAGE_CHAT_MARKER)
    }.onFailure { SafeLog.d(TAG, "Channel description unavailable: ${it.message}") }
        .getOrDefault(false)

    /**
     * TDLib loads pages in the background and answers 404 once done, so each page needs a moment to
     * land.
     */
    private suspend fun loadEveryChat(chatList: String) {
        var page = 0
        while (page++ < MAX_CHAT_LIST_PAGES) {
            val loaded = runCatchingCancellable {
                send(td("loadChats") {
                    put("chat_list", td(chatList))
                    put("limit", CHAT_LIST_PAGE)
                })
            }
            if (loaded.isFailure) {
                SafeLog.d(TAG, "Chat list page $page ended: ${loaded.exceptionOrNull()?.message}")
                return
            }
            delay(CHAT_LIST_SETTLE_MS.milliseconds)
        }
    }

    /** Only an own private channel with the drive title is adopted. */
    private suspend fun adoptStorageChat(chatIds: Collection<Long>): Long? {
        for (chatId in chatIds) {
            val adopted = runCatchingCancellable {
                val chat = getChat(chatId)
                if (chat.string("title") != STORAGE_CHAT_TITLE) return@runCatchingCancellable null
                val type = chat["type"]?.takeIf { it.type == "chatTypeSupergroup" }
                    ?: return@runCatchingCancellable null
                if (!type.bool("is_channel")) return@runCatchingCancellable null
                val supergroupId = type.long("supergroup_id")
                if (!isOwnPrivateChannel(supergroupId)) return@runCatchingCancellable null
                val fullInfo = getSupergroupFullInfo(supergroupId)
                writeMarker(chatId, fullInfo.string("description"))
                SafeLog.d(TAG, "Adopted existing storage channel")
                chatId
            }.getOrNull()
            if (adopted != null) return adopted
        }
        return null
    }

    override fun uploadDocument(
        chatId: Long,
        localPath: String,
        fileName: String,
        mimeType: String,
        caption: String,
        thumbnailPath: String?
    ): Flow<TelegramUploadEvent> = callbackFlow<TelegramUploadEvent> {
        val thumbnail = thumbnailPath?.let {
            td("inputThumbnail") {
                put("thumbnail", localFile(it))
                put("width", THUMBNAIL_EDGE)
                put("height", THUMBNAIL_EDGE)
            }
        }
        var finished = false
        var sentMessageId = 0L
        val subscribed = CompletableDeferred<Unit>()
        val pendingMessageId = CompletableDeferred<Long>()
        val pendingFile = CompletableDeferred<Int?>()

        val job = launch {
            updates.onSubscription { subscribed.complete(Unit) }.collect { update ->
                val pendingId = pendingMessageId.await()
                val pendingFileId = pendingFile.await()
                when (update.type) {
                    "updateFile" -> {
                        val file = update["file"] ?: return@collect
                        if (pendingFileId != null && file.int("id") == pendingFileId) {
                            val total = file.long("size").takeIf { it > 0 } ?: file.long("expected_size")
                            trySend(
                                TelegramUploadEvent.Progress(
                                    file["remote"]?.long("uploaded_size") ?: 0,
                                    total
                                )
                            )
                        }
                    }

                    "updateMessageSendSucceeded" -> {
                        if (update.long("old_message_id") == pendingId) {
                            val message = update["message"]
                            sentMessageId = message?.long("id") ?: sentMessageId
                            val document = message?.toRemoteDocument()
                            finished = true
                            if (document != null) {
                                trySend(TelegramUploadEvent.Completed(document))
                                close()
                            } else {
                                close(TelegramException(500, "Sent message is not a document"))
                            }
                        }
                    }

                    "updateMessageSendFailed" -> {
                        if (update.long("old_message_id") == pendingId) {
                            finished = true
                            val error = update["error"]
                            close(
                                TelegramException.from(
                                    error?.int("code") ?: 500,
                                    error?.string("message").orEmpty()
                                )
                            )
                        }
                    }
                }
            }
        }

        subscribed.await()
        val pending = paced {
            withDocumentSchema { nested ->
                sendMessage(chatId, documentContent(nested, localFile(localPath), thumbnail, true, caption))
            }
        }
        sentMessageId = pending.long("id")
        pendingFile.complete(pending["content"]?.documentFile()?.int("id"))
        pendingMessageId.complete(sentMessageId)
        trySend(TelegramUploadEvent.Started(sentMessageId))

        awaitClose {
            job.cancel()
            if (!finished) {
                client?.let { active ->
                    fireAndForget(active, td("deleteMessages") {
                        put("chat_id", chatId)
                        putLongs("message_ids", listOf(sentMessageId))
                        put("revoke", true)
                    })
                }
            }
        }
    }.buffer(capacity = 64)

    override suspend fun copyDocument(
        chatId: Long,
        remoteFileId: String,
        fileName: String,
        mimeType: String,
        caption: String
    ): RemoteDocument {
        val subscribed = CompletableDeferred<Unit>()
        val pendingMessageId = CompletableDeferred<Long>()

        val (pending, outcome) = coroutineScope {
            val outcome = async {
                withTimeoutOrNull(COPY_TIMEOUT_MS.milliseconds) {
                    updates.onSubscription { subscribed.complete(Unit) }.first { update ->
                        val pendingId = pendingMessageId.await()
                        (update.type == "updateMessageSendSucceeded" ||
                                update.type == "updateMessageSendFailed") &&
                                update.long("old_message_id") == pendingId
                    }
                }
            }
            subscribed.await()
            val remote = td("inputFileRemote") { put("id", remoteFileId) }
            val pending = paced {
                withDocumentSchema { nested ->
                    sendMessage(chatId, documentContent(nested, remote, null, false, caption))
                }
            }
            pendingMessageId.complete(pending.long("id"))
            pending to outcome.await()
        }
        return when (outcome?.type) {
            "updateMessageSendSucceeded" -> outcome["message"]?.toRemoteDocument()
                ?: throw TelegramException(500, "Copied message is not a document")

            "updateMessageSendFailed" -> {
                val error = outcome["error"]
                throw TelegramException.from(error?.int("code") ?: 500, error?.string("message").orEmpty())
            }

            else -> pending.toRemoteDocument() ?: throw TelegramException(500, "Copy did not complete")
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    override fun downloadDocument(remoteFileId: String): Flow<TelegramDownloadEvent> =
        callbackFlow<TelegramDownloadEvent> {
            val subscribed = CompletableDeferred<Unit>()
            val downloadedFileId = CompletableDeferred<Int>()

            val job = launch {
                updates.onSubscription { subscribed.complete(Unit) }
                    .filter { it.type == "updateFile" }
                    .mapNotNull { it["file"] }
                    .filter { it.int("id") == downloadedFileId.await() }
                    .collect { file ->
                        val readyPath = file.readyPath()
                        if (readyPath != null) {
                            trySend(TelegramDownloadEvent.Completed(readyPath, file.long("size")))
                            close()
                        } else {
                            trySend(
                                TelegramDownloadEvent.Progress(
                                    file["local"]?.long("downloaded_size") ?: 0,
                                    file.long("size").takeIf { it > 0 } ?: file.long("expected_size")
                                )
                            )
                        }
                    }
            }

            subscribed.await()
            val file = remoteFile(remoteFileId)
            val fileId = file.int("id")
            downloadedFileId.complete(fileId)

            file.readyPath()?.let { path ->
                trySend(TelegramDownloadEvent.Completed(path, file.long("size")))
                close()
            }

            if (!isClosedForSend) {
                if (file["local"]?.bool("is_downloading_completed") == true) {
                    send(td("deleteFile") { put("file_id", fileId) })
                }
                val started = downloadFile(fileId, DOWNLOAD_PRIORITY, synchronous = false)
                started.readyPath()?.let { path ->
                    trySend(TelegramDownloadEvent.Completed(path, started.long("size")))
                    close()
                }
            }

            val resumer = launch {
                while (true) {
                    delay(DOWNLOAD_RESUME_INTERVAL_MS)
                    val current = runCatching { getFile(fileId) }.getOrNull() ?: continue
                    val local = current["local"]
                    if (local?.bool("is_downloading_completed") == true) break
                    if (local?.bool("is_downloading_active") != true) {
                        runCatching { downloadFile(fileId, DOWNLOAD_PRIORITY, synchronous = false) }
                    }
                }
            }

            awaitClose {
                resumer.cancel()
                job.cancel()
                client?.let { active ->
                    fireAndForget(active, td("cancelDownloadFile") {
                        put("file_id", fileId)
                        put("only_if_pending", true)
                    })
                }
            }
        }.buffer(capacity = 64)

    override suspend fun fetchThumbnail(chatId: Long, messageId: Long): ByteArray? {
        val message = runCatching { getMessage(chatId, messageId) }.getOrNull() ?: return null
        val content = message["content"] ?: return null
        val (thumbnailFile, miniThumbnail) = when (content.type) {
            "messageDocument" -> content["document"]?.let {
                it["thumbnail"]?.get("file") to it["minithumbnail"]?.bytes("data")
            }

            "messageVideo" -> content["video"]?.let {
                it["thumbnail"]?.get("file") to it["minithumbnail"]?.bytes("data")
            }

            "messageAnimation" -> content["animation"]?.let {
                it["thumbnail"]?.get("file") to it["minithumbnail"]?.bytes("data")
            }

            "messagePhoto" -> content["photo"]?.let { photo ->
                val sizes = photo.objects("sizes")
                val small = sizes.filter { it.int("width") >= THUMBNAIL_EDGE }
                    .minByOrNull { it.int("width") }
                    ?: sizes.maxByOrNull { it.int("width") }
                small?.get("photo") to photo["minithumbnail"]?.bytes("data")
            }

            else -> null
        } ?: (null to null)

        thumbnailFile?.let { file ->
            val downloaded = runCatching {
                downloadFile(file.int("id"), THUMBNAIL_PRIORITY, synchronous = true)
            }.getOrNull()
            val path = downloaded?.get("local")?.string("path")?.takeIf { it.isNotEmpty() }
            if (path != null) {
                runCatching { pathOf(path).readBytes() }.getOrNull()?.let { return it }
            }
        }
        return miniThumbnail
    }

    private suspend fun remoteFile(remoteFileId: String): TdObject = try {
        getRemoteFile(remoteFileId, "fileTypeDocument")
    } catch (documentFailure: TelegramException) {
        try {
            getRemoteFile(remoteFileId, "fileTypePhoto")
        } catch (_: TelegramException) {
            throw documentFailure
        }
    }

    private suspend fun getRemoteFile(remoteFileId: String, fileType: String): TdObject =
        send(td("getRemoteFile") {
            put("remote_file_id", remoteFileId)
            put("file_type", td(fileType))
        })

    override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo =
        remoteFile(remoteFileId).toInfo()

    override suspend fun getFileInfo(fileId: Int): TelegramFileInfo = getFile(fileId).toInfo()

    override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) {
        downloadFile(fileId, STREAM_PRIORITY, offset = offset, limit = limit, synchronous = false)
    }

    /** TDLib answers with filePart on 1.8.56 and data on later versions; both carry data. */
    override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray =
        send(td("readFilePart") {
            put("file_id", fileId)
            put("offset", offset)
            put("count", count)
        }).bytes("data") ?: ByteArray(0)

    override suspend fun cancelFileDownload(fileId: Int) {
        send(td("cancelDownloadFile") {
            put("file_id", fileId)
            put("only_if_pending", false)
        })
    }

    override suspend fun clearDownloadedFiles() {
        if (client == null) {
            (tdlibDir() / "files").deleteRecursively()
            return
        }
        send(td("optimizeStorage") {
            put("size", 0)
            put("ttl", 0)
            put("count", 0)
            put("immunity_delay", 0)
            put("file_types", JsonNull)
            put("chat_ids", JsonNull)
            put("exclude_chat_ids", JsonNull)
            put("return_deleted_file_statistics", false)
            put("chat_limit", 0)
        })
    }

    override suspend fun deleteLocalCopy(remoteFileId: String) {
        send(td("deleteFile") { put("file_id", remoteFile(remoteFileId).int("id")) })
    }

    override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> =
        updates.filter { it.type == "updateFile" }
            .mapNotNull { it["file"] }
            .filter { it.int("id") == fileId }
            .map { it.toInfo() }

    /**
     * Search rather than getChatHistory: history answers from TDLib's cache, which on a fresh
     * session is nearly empty.
     */
    override suspend fun fetchDocuments(
        chatId: Long,
        fromMessageId: Long,
        limit: Int
    ): RemoteDocumentPage {
        if (fromMessageId == 0L) {
            runCatching { openChat(chatId) }
        }

        var found = searchChatMessages(chatId, "", fromMessageId, limit, null).objects("messages")
        var attempts = 0
        while (fromMessageId == 0L && found.isEmpty() && attempts++ < HISTORY_RETRIES) {
            delay(HISTORY_RETRY_MS.milliseconds)
            found = searchChatMessages(chatId, "", fromMessageId, limit, null).objects("messages")
        }

        val documents = found.mapNotNull { it.toRemoteDocument() }
        val oldest = found.lastOrNull()?.long("id") ?: 0L
        SafeLog.d(
            TAG,
            "Page from=$fromMessageId messages=${found.size} " +
                    "mapped=${documents.size} next=$oldest"
        )
        return RemoteDocumentPage(
            documents = documents,
            nextFromMessageId = if (found.isEmpty()) 0L else oldest
        )
    }

    private suspend fun searchChatMessages(
        chatId: Long,
        query: String,
        fromMessageId: Long,
        limit: Int,
        filter: JsonObject?
    ): TdObject = send(td("searchChatMessages") {
        put("chat_id", chatId)
        put("query", query)
        put("sender_id", JsonNull)
        put("from_message_id", fromMessageId)
        put("offset", 0)
        put("limit", limit)
        putObject("filter", filter)
    })

    override suspend fun getDocument(chatId: Long, messageId: Long): RemoteDocument? =
        runCatching { getMessage(chatId, messageId).toRemoteDocument() }.getOrNull()

    override suspend fun editCaption(chatId: Long, messageId: Long, caption: String) {
        ownWrites.wroteCaption(messageId, caption)
        paced {
            send(td("editMessageCaption") {
                put("chat_id", chatId)
                put("message_id", messageId)
                put("reply_markup", JsonNull)
                put("caption", formattedText(caption))
                put("show_caption_above_media", false)
            })
        }
    }

    override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>) {
        if (messageIds.isEmpty()) return
        ownWrites.deleted(messageIds)
        messageIds.chunked(DELETE_BATCH).forEach { batch ->
            paced {
                send(td("deleteMessages") {
                    put("chat_id", chatId)
                    putLongs("message_ids", batch)
                    put("revoke", true)
                })
            }
        }
    }

    override fun messageChanges(chatId: Long): Flow<MessageChange> = updates.mapNotNull { update ->
        when (update.type) {
            "updateNewMessage" -> update["message"]
                ?.takeIf { it.long("chat_id") == chatId && it["sending_state"] == null }
                ?.takeUnless { ownWrites.isOwnContent(it.long("id"), it["content"]?.captionText()) }
                ?.let { MessageChange.Updated(it.long("id")) }

            "updateMessageContent" -> {
                val messageId = update.long("message_id")
                if (update.long("chat_id") == chatId &&
                    !ownWrites.isOwnContent(messageId, update["new_content"]?.captionText())
                ) {
                    MessageChange.Updated(messageId)
                } else {
                    null
                }
            }

            "updateDeleteMessages" ->
                if (update.long("chat_id") == chatId && update.bool("is_permanent") &&
                    !update.bool("from_cache")
                ) {
                    ownWrites.deletedElsewhere(update.longs("message_ids"))
                        .takeIf { it.isNotEmpty() }
                        ?.let { MessageChange.Deleted(it) }
                } else {
                    null
                }

            else -> null
        }
    }

    override suspend fun openChat(chatId: Long) {
        send(td("openChat") { put("chat_id", chatId) })
    }

    override suspend fun closeChat(chatId: Long) {
        send(td("closeChat") { put("chat_id", chatId) })
    }

    private suspend fun getChat(chatId: Long): TdObject = send(td("getChat") { put("chat_id", chatId) })

    private suspend fun getSupergroup(supergroupId: Long): TdObject =
        send(td("getSupergroup") { put("supergroup_id", supergroupId) })

    private suspend fun getSupergroupFullInfo(supergroupId: Long): TdObject =
        send(td("getSupergroupFullInfo") { put("supergroup_id", supergroupId) })

    private suspend fun getMessage(chatId: Long, messageId: Long): TdObject = send(td("getMessage") {
        put("chat_id", chatId)
        put("message_id", messageId)
    })

    private suspend fun getFile(fileId: Int): TdObject = send(td("getFile") { put("file_id", fileId) })

    private suspend fun downloadFile(
        fileId: Int,
        priority: Int,
        offset: Long = 0,
        limit: Long = 0,
        synchronous: Boolean
    ): TdObject = send(td("downloadFile") {
        put("file_id", fileId)
        put("priority", priority)
        put("offset", offset)
        put("limit", limit)
        put("synchronous", synchronous)
    })

    /** Older TDLib requires chat_list to be absent; newer ones take null for every list. */
    private suspend fun searchChatsOnServer(): List<Long> = send(td("searchChatsOnServer") {
        put("query", STORAGE_CHAT_TITLE)
        put("limit", CHAT_SEARCH_LIMIT)
    }).longs("chat_ids")

    private suspend fun getChats(chatList: String): List<Long> = send(td("getChats") {
        put("chat_list", td(chatList))
        put("limit", CHAT_LIST_LIMIT)
    }).longs("chat_ids")

    private suspend fun sendMessage(chatId: Long, content: JsonObject): TdObject =
        send(td("sendMessage") {
            put("chat_id", chatId)
            put("input_message_content", content)
        })

    private fun localFile(path: String): JsonObject = td("inputFileLocal") { put("path", path) }

    /**
     * TDLib 1.8.66 wraps the file in an inputDocument; 1.8.56 puts it on the message content. The
     * shapes share a field name, so the first rejection switches to the other for the session.
     */
    private fun documentContent(
        nested: Boolean,
        file: JsonObject,
        thumbnail: JsonObject?,
        disableContentTypeDetection: Boolean,
        caption: String
    ): JsonObject = td("inputMessageDocument") {
        if (nested) {
            put("document", td("inputDocument") {
                put("document", file)
                putObject("thumbnail", thumbnail)
                put("disable_content_type_detection", disableContentTypeDetection)
            })
        } else {
            put("document", file)
            putObject("thumbnail", thumbnail)
            put("disable_content_type_detection", disableContentTypeDetection)
        }
        put("caption", formattedText(caption))
    }

    private suspend fun <T> withDocumentSchema(block: suspend (nested: Boolean) -> T): T {
        val known = nestedDocumentSchema
        if (known != null) return block(known)
        return try {
            block(true).also { nestedDocumentSchema = true }
        } catch (e: TelegramException) {
            if (e.code != 400 || !e.isSchemaMismatch()) throw e
            SafeLog.d(TAG, "TDLib takes the flat document schema")
            block(false).also { nestedDocumentSchema = false }
        }
    }

    private fun TelegramException.isSchemaMismatch(): Boolean =
        message.contains("parse", ignoreCase = true) ||
                message.contains("Unknown class", ignoreCase = true) ||
                message.contains("expected", ignoreCase = true)

    private fun tdlibDir() = storagePaths.filesDir / TDLIB_DIR

    private fun TdObject.captionText(): String? = when (type) {
        "messageDocument", "messageAudio", "messageVideo", "messagePhoto", "messageAnimation" ->
            this["caption"]?.string("text")

        else -> null
    }

    private fun TdObject.documentFile(): TdObject? = when (type) {
        "messageDocument" -> this["document"]?.get("document")
        else -> null
    }

    /**
     * A flood wait applies to the whole account, so every message-creating call waits behind one
     * pacer.
     */
    private suspend fun <T> paced(block: suspend () -> T): T =
        pacer.paced { withRateLimitRetry(block) }

    private suspend fun <T> withRateLimitRetry(block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: TelegramException) {
                if (!e.isRateLimit || attempt++ >= RATE_LIMIT_RETRIES) throw e
                delay(
                    (((e.retryAfterSeconds ?: RATE_LIMIT_FALLBACK_SECONDS) + 1) * 1000L).milliseconds
                )
            }
        }
    }

    private fun TdObject.toInfo(): TelegramFileInfo {
        val local = this["local"]
        return TelegramFileInfo(
            fileId = int("id"),
            sizeBytes = long("size").takeIf { it > 0 } ?: long("expected_size"),
            localPath = local?.string("path")?.takeIf { it.isNotEmpty() },
            isDownloadingCompleted = local?.bool("is_downloading_completed") == true,
            isDownloadingActive = local?.bool("is_downloading_active") == true,
            downloadOffset = local?.long("download_offset") ?: 0,
            downloadedPrefixSize = local?.long("downloaded_prefix_size") ?: 0
        )
    }

    private fun TdObject.toRemoteDocument(): RemoteDocument? {
        val body = this["content"] ?: return null
        return when (body.type) {
            "messageDocument" -> body["document"]?.let { document ->
                remoteDocument(
                    file = document["document"],
                    fileName = document.string("file_name"),
                    mimeType = document.string("mime_type"),
                    caption = body["caption"]?.string("text").orEmpty(),
                    miniThumbnail = document["minithumbnail"]?.bytes("data")
                )
            }

            "messageAudio" -> body["audio"]?.let { audio ->
                remoteDocument(
                    file = audio["audio"],
                    fileName = audio.string("file_name"),
                    mimeType = audio.string("mime_type"),
                    caption = body["caption"]?.string("text").orEmpty(),
                    miniThumbnail = audio["album_cover_minithumbnail"]?.bytes("data")
                )
            }

            "messageVideo" -> body["video"]?.let { video ->
                remoteDocument(
                    file = video["video"],
                    fileName = video.string("file_name"),
                    mimeType = video.string("mime_type"),
                    caption = body["caption"]?.string("text").orEmpty(),
                    miniThumbnail = video["minithumbnail"]?.bytes("data")
                )
            }

            "messageAnimation" -> body["animation"]?.let { animation ->
                remoteDocument(
                    file = animation["animation"],
                    fileName = animation.string("file_name"),
                    mimeType = animation.string("mime_type"),
                    caption = body["caption"]?.string("text").orEmpty(),
                    miniThumbnail = animation["minithumbnail"]?.bytes("data")
                )
            }

            "messagePhoto" -> body["photo"]?.let { photo ->
                photo.objects("sizes").mapNotNull { it["photo"] }.maxByOrNull { it.long("size") }
                    ?.let { largest ->
                        remoteDocument(
                            file = largest,
                            fileName = "photo_${long("id")}.jpg",
                            mimeType = "image/jpeg",
                            caption = body["caption"]?.string("text").orEmpty(),
                            miniThumbnail = photo["minithumbnail"]?.bytes("data")
                        )
                    }
            }

            else -> null
        }
    }

    private fun TdObject.remoteDocument(
        file: TdObject?,
        fileName: String,
        mimeType: String,
        caption: String,
        miniThumbnail: ByteArray?
    ): RemoteDocument? {
        val remote = file?.get("remote") ?: return null
        val remoteId = remote.string("id")
        if (remoteId.isEmpty()) return null
        return RemoteDocument(
            chatId = long("chat_id"),
            messageId = long("id"),
            remoteFileId = remoteId,
            uniqueFileId = remote.string("unique_id"),
            fileName = fileName,
            mimeType = mimeType,
            sizeBytes = file.long("size"),
            caption = caption,
            dateSeconds = int("date"),
            miniThumbnail = miniThumbnail
        )
    }

    private fun TdObject?.toChannel(): CodeDeliveryChannel = when (this?.type) {
        "authenticationCodeTypeTelegramMessage" -> CodeDeliveryChannel.TELEGRAM_APP
        "authenticationCodeTypeSms" -> CodeDeliveryChannel.SMS
        "authenticationCodeTypeSmsWord" -> CodeDeliveryChannel.SMS_WORD
        "authenticationCodeTypeSmsPhrase" -> CodeDeliveryChannel.SMS_PHRASE
        "authenticationCodeTypeCall" -> CodeDeliveryChannel.CALL
        "authenticationCodeTypeFlashCall" -> CodeDeliveryChannel.FLASH_CALL
        "authenticationCodeTypeMissedCall" -> CodeDeliveryChannel.MISSED_CALL
        "authenticationCodeTypeFragment" -> CodeDeliveryChannel.FRAGMENT
        "authenticationCodeTypeFirebaseAndroid",
        "authenticationCodeTypeFirebaseIos" -> CodeDeliveryChannel.FIREBASE

        else -> CodeDeliveryChannel.OTHER
    }

    private fun TdObject?.codeLength(): Int? = when (this?.type) {
        "authenticationCodeTypeTelegramMessage",
        "authenticationCodeTypeSms",
        "authenticationCodeTypeCall",
        "authenticationCodeTypeMissedCall",
        "authenticationCodeTypeFragment",
        "authenticationCodeTypeFirebaseAndroid",
        "authenticationCodeTypeFirebaseIos" -> int("length").takeIf { it > 0 }

        else -> null
    }

    /**
     * TDLib keeps reporting a completed copy after its cache file is removed, so the bytes must
     * still be on disk.
     */
    private fun TdObject.readyPath(): String? {
        val local = this["local"] ?: return null
        if (!local.bool("is_downloading_completed")) return null
        val path = local.string("path")
        if (path.isEmpty()) return null
        return path.takeIf { pathOf(it).exists() }
    }

    companion object {
        private const val TAG = "TdJsonTelegramClient"
        private const val TDLIB_DIR = "tdlib"
        private const val RECEIVE_TIMEOUT_SECONDS = 1.0
        private const val CLIENT_WAIT_LIMIT_MS = 5_000
        private const val REQUEST_TIMEOUT_MS = 45_000L
        private const val PROXY_TEST_DC = 2
        private const val PROXY_NEEDS_CLIENT_CODE = 401
        private const val PROXY_TEST_TIMEOUT_SECONDS = 20.0
        private const val PROXY_READY_WAIT_MS = 10_000L
        private const val REQUEST_TIMEOUT_CODE = 408
        private const val COPY_TIMEOUT_MS = 30_000L
        private const val CLIENT_WAIT_STEP_MS = 10L
        private const val DOWNLOAD_PRIORITY = 16
        const val DOWNLOAD_RESUME_INTERVAL_MS = 15_000L
        private const val THUMBNAIL_PRIORITY = 24
        private const val THUMBNAIL_EDGE = 320
        private const val DELETE_BATCH = 100
        private const val RATE_LIMIT_RETRIES = 5
        private const val RATE_LIMIT_FALLBACK_SECONDS = 5
        private const val STREAM_PRIORITY = 32
        private const val MARKER_SEPARATOR = "\n"
        private const val DISCOVERY_ATTEMPTS = 8
        private const val DISCOVERY_RETRY_MS = 1_500L
        private const val AUTH_WAIT_MS = 30_000L
        private const val CHAT_SEARCH_LIMIT = 50
        private const val CHAT_LIST_SETTLE_MS = 150L
        private const val CHAT_LIST_PAGE = 100
        private const val CHAT_LIST_LIMIT = 1_000
        private const val MAX_CHAT_LIST_PAGES = 50
        private val CHAT_LISTS = listOf("chatListMain", "chatListArchive")
        private val INTERNAL_DOCUMENT_NAMES = listOf(
            "teledrive.folders.json",
            "teledrive.keybackup"
        )
        private const val HISTORY_RETRIES = 3
        private const val HISTORY_RETRY_MS = 400L
        private const val PHOTO_PRIORITY = 16
        private const val PHOTO_UPDATE_WAIT_MS = 15_000L
        private const val PHOTO_UPDATE_POLL_MS = 500L
        private const val MAX_LABEL_LENGTH = 48
        private const val STORAGE_CHAT_TITLE = "TeleDrive"
        private const val WRONG_DATABASE_KEY_CODE = 401
        private const val CLOSE_WAIT_LIMIT_MS = 5_000L
        private const val PREVIEW_PRIORITY = 1
        const val STORAGE_CHAT_MARKER = "#teledrive-storage"
    }
}
