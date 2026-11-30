package com.drdisagree.teledrive.core.telegram.tdjson

import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.telegram.TdlibDatabaseKeyProvider
import com.drdisagree.teledrive.core.telegram.TelegramAuthState
import com.drdisagree.teledrive.core.telegram.TelegramCredentials
import com.drdisagree.teledrive.core.telegram.TelegramPacer
import com.drdisagree.teledrive.core.telegram.TelegramProxy
import com.drdisagree.teledrive.core.telegram.TelegramProxyType
import com.drdisagree.teledrive.core.telegram.TelegramUploadEvent
import com.drdisagree.teledrive.testing.unused
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okio.Path
import okio.Path.Companion.toOkioPath

class TdJsonTelegramClientTest {

    private val root = File.createTempFile("tdjson", "").also {
        it.delete()
        it.mkdirs()
    }

    @AfterTest
    fun cleanup() {
        root.deleteRecursively()
    }

    /** Answers requests with [respond]; returns nothing for a null answer. */
    private class FakeTdLib(
        val respond: FakeTdLib.(TdObject) -> JsonObject?
    ) : TdJsonTransport {
        val requests = CopyOnWriteArrayList<TdObject>()
        private val outbox = LinkedBlockingQueue<String>()

        fun emit(update: JsonObject, clientId: Int = 1) {
            outbox.put(JsonObject(update + ("@client_id" to JsonPrimitive(clientId))).toString())
        }

        fun request(type: String): TdObject? = requests.lastOrNull { it.type == type }

        override fun createClientId(): Int = 1

        override fun send(clientId: Int, request: String) {
            val parsed = TdObject.parse(request)!!
            requests.add(parsed)
            val answer = respond(parsed) ?: return
            val extra = parsed.json["@extra"]!!
            outbox.put(
                JsonObject(answer + mapOf("@extra" to extra, "@client_id" to JsonPrimitive(clientId)))
                    .toString()
            )
        }

        override fun receive(timeoutSeconds: Double): String? =
            outbox.poll((timeoutSeconds * 1000).toLong(), TimeUnit.MILLISECONDS)

        override fun execute(request: String): String? = null
    }

    private fun client(transport: TdJsonTransport) = TdJsonTelegramClient(
        transport = transport,
        storagePaths = object : AppStoragePaths by unused() {
            override val filesDir: Path = root.toOkioPath()
        },
        databaseKeyProvider = object : TdlibDatabaseKeyProvider {
            override fun databaseKey(): ByteArray = ByteArray(32) { it.toByte() }
        },
        pacer = TelegramPacer(),
        device = TdDeviceInfo("iPhone", "iOS 26", "1.0", "en")
    )

    private fun authState(type: String) = td("updateAuthorizationState") {
        put("authorization_state", td(type))
    }

    private fun ok() = td("ok")

    @Test
    fun startSendsParametersAndFollowsAuthorizationStates() = runBlocking {
        val fake = FakeTdLib { request ->
            when (request.type) {
                "getOption" -> {
                    emit(authState("authorizationStateWaitTdlibParameters"))
                    td("optionValueString") { put("value", "1.8.66") }
                }

                "setTdlibParameters" -> {
                    emit(authState("authorizationStateWaitPhoneNumber"))
                    ok()
                }

                else -> ok()
            }
        }
        val client = client(fake)
        client.start(TelegramCredentials(apiId = 42, apiHash = "hash"))

        withTimeout(5_000) {
            client.authState.first { it == TelegramAuthState.WaitingForPhoneNumber }
        }
        val parameters = assertNotNull(fake.request("setTdlibParameters"))
        assertEquals(42, parameters.int("api_id"))
        assertEquals("iPhone", parameters.string("device_model"))
        assertEquals(32, parameters.bytes("database_encryption_key")?.size)
        assertTrue(parameters.string("database_directory").endsWith("tdlib/db"))
    }

    @Test
    fun readsInt64FieldsWrittenAsStrings() = runBlocking {
        val fake = FakeTdLib { request ->
            when (request.type) {
                "getMe" -> td("user") {
                    put("id", "9007199254740993")
                    put("first_name", "Ada")
                    put("is_premium", true)
                    put("usernames", td("usernames") {
                        put("active_usernames", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("ada"))))
                    })
                }

                else -> ok()
            }
        }
        val client = client(fake)
        client.start(TelegramCredentials(1, "h"))

        val user = client.getCurrentUser()
        assertEquals(9_007_199_254_740_993L, user.id)
        assertEquals("ada", user.username)
        assertTrue(user.isPremium)
    }

    @Test
    fun errorsBecomeTelegramExceptions() = runBlocking {
        val fake = FakeTdLib { request ->
            if (request.type == "getMe") {
                td("error") {
                    put("code", 429)
                    put("message", "Too Many Requests: retry after 7")
                }
            } else {
                ok()
            }
        }
        val client = client(fake)
        client.start(TelegramCredentials(1, "h"))

        val failure = runCatching { client.getCurrentUser() }.exceptionOrNull()
        val telegram = assertNotNull(failure as? com.drdisagree.teledrive.core.telegram.TelegramException)
        assertEquals(429, telegram.code)
    }

    @Test
    fun proxyRequestCarriesBothSchemas() = runBlocking {
        val fake = FakeTdLib { request ->
            when (request.type) {
                "getOption" -> {
                    emit(authState("authorizationStateWaitPhoneNumber"))
                    ok()
                }

                "getProxies" -> td("proxies") { put("proxies", kotlinx.serialization.json.JsonArray(emptyList())) }
                "addProxy" -> td("addedProxy") { put("id", 1) }
                else -> ok()
            }
        }
        val client = client(fake)
        client.start(TelegramCredentials(1, "h"))
        withTimeout(5_000) { client.authState.first { it == TelegramAuthState.WaitingForPhoneNumber } }

        client.applyProxy(
            TelegramProxy(
                host = "proxy.example",
                port = 443,
                type = TelegramProxyType.MTPROTO,
                secret = "3q2-7w"
            )
        )
        val added = assertNotNull(fake.request("addProxy"))
        assertEquals("proxy.example", added.string("server"))
        assertEquals("proxy.example", added["proxy"]?.string("server"))
        assertEquals("deadbeef", added["type"]?.string("secret"))
        assertEquals("deadbeef", added["proxy"]?.get("type")?.string("secret"))
    }

    @Test
    fun uploadFallsBackToFlatDocumentSchema() = runBlocking {
        var nextMessageId = 100L
        val fake = FakeTdLib { request ->
            when (request.type) {
                "sendMessage" -> {
                    val document = request["input_message_content"]!!["document"]!!
                    if (document.type == "inputDocument") {
                        td("error") {
                            put("code", 400)
                            put("message", "Failed to parse JSON object as TDLib request: Unknown class \"inputDocument\"")
                        }
                    } else {
                        val pendingId = nextMessageId++
                        emit(td("updateMessageSendSucceeded") {
                            put("old_message_id", pendingId)
                            put("message", message(id = 555, chatId = -1001))
                        })
                        message(id = pendingId, chatId = -1001)
                    }
                }

                else -> ok()
            }
        }
        val client = client(fake)
        client.start(TelegramCredentials(1, "h"))

        val events = withTimeout(5_000) {
            client.uploadDocument(-1001, "/tmp/a.bin", "a.bin", "application/octet-stream", "cap", null)
                .toList()
        }
        val completed = assertNotNull(events.filterIsInstance<TelegramUploadEvent.Completed>().singleOrNull())
        assertEquals(555L, completed.document.messageId)
        assertEquals("remote-555", completed.document.remoteFileId)
        val sends = fake.requests.filter { it.type == "sendMessage" }
        assertEquals(2, sends.size)
        assertEquals("inputFileLocal", sends.last()["input_message_content"]!!["document"]!!.type)
    }

    private fun message(id: Long, chatId: Long): JsonObject = td("message") {
        put("id", id.toString())
        put("chat_id", chatId.toString())
        put("date", 1_700_000_000)
        put("content", td("messageDocument") {
            put("caption", formattedText("cap"))
            put("document", td("document") {
                put("file_name", "a.bin")
                put("mime_type", "application/octet-stream")
                put("document", td("file") {
                    put("id", 7)
                    put("size", "12")
                    put("remote", td("remoteFile") {
                        put("id", "remote-$id")
                        put("unique_id", "u-$id")
                    })
                })
            })
        })
    }

    @Suppress("unused")
    private fun JsonObject.str(name: String) = this[name]!!.jsonPrimitive.content

    @Suppress("unused")
    private fun JsonObject.obj(name: String) = this[name]!!.jsonObject
}
