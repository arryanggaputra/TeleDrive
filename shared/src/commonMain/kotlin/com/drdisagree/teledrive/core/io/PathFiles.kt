package com.drdisagree.teledrive.core.io

import com.drdisagree.teledrive.core.io.*
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.use

/**
 * java.io.File-shaped helpers over okio, so shared code reads the same on every platform.
 * Every helper uses [FileSystem.SYSTEM]; failures that Path reports as `false` or `null`
 * are reported the same way here.
 */
val fileSystem: FileSystem get() = FileSystem.SYSTEM

fun pathOf(path: String): Path = path.toPath(normalize = false)

val Path.absolutePath: String
    get() = (if (isAbsolute) this else fileSystem.canonicalizeOrSelf(this)).toString()

val Path.path: String get() = toString()

val Path.parentFile: Path? get() = parent

val Path.extension: String get() = name.substringAfterLast('.', "")

val Path.nameWithoutExtension: String get() = name.substringBeforeLast('.')

fun Path.exists(): Boolean = fileSystem.exists(this)

val Path.isFile: Boolean get() = fileSystem.metadataOrNull(this)?.isRegularFile == true

val Path.isDirectory: Boolean get() = fileSystem.metadataOrNull(this)?.isDirectory == true

/** Size in bytes, 0 when missing, like Path.length(). */
fun Path.length(): Long = fileSystem.metadataOrNull(this)?.size ?: 0L

/** Epoch millis of the last modification, 0 when unknown. */
fun Path.lastModified(): Long =
    fileSystem.metadataOrNull(this)?.lastModifiedAtMillis ?: 0L

fun Path.mkdirs(): Boolean = try {
    fileSystem.createDirectories(this)
    true
} catch (_: IOException) {
    false
}

fun Path.delete(): Boolean = try {
    if (!exists()) false else {
        fileSystem.delete(this, mustExist = false)
        true
    }
} catch (_: IOException) {
    false
}

fun Path.deleteRecursively(): Boolean = try {
    fileSystem.deleteRecursively(this, mustExist = false)
    true
} catch (_: IOException) {
    false
}

fun Path.listFiles(): List<Path>? = fileSystem.listOrNull(this)

fun Path.walkTopDown(): Sequence<Path> = walkTopDown { true }

/**
 * Pre-order walk that descends into a directory only when [onEnter] accepts it, like
 * FileTreeWalk.onEnter; unreadable directories are skipped.
 */
fun Path.walkTopDown(onEnter: (Path) -> Boolean): Sequence<Path> = sequence {
    val root = this@walkTopDown
    if (!root.isDirectory) {
        if (root.exists()) yield(root)
        return@sequence
    }
    val pending = ArrayDeque<Path>()
    pending.addLast(root)
    while (pending.isNotEmpty()) {
        val current = pending.removeLast()
        if (current.isDirectory) {
            if (!onEnter(current)) continue
            yield(current)
            fileSystem.listOrNull(current)?.asReversed()?.forEach(pending::addLast)
        } else {
            yield(current)
        }
    }
}

fun Path.renameTo(target: Path): Boolean = try {
    fileSystem.atomicMove(this, target)
    true
} catch (_: IOException) {
    false
}

fun Path.copyTo(target: Path, overwrite: Boolean = false): Path {
    if (target.exists()) {
        if (!overwrite) throw IOException("$target already exists")
        fileSystem.delete(target)
    }
    target.parent?.let { fileSystem.createDirectories(it) }
    fileSystem.copy(this, target)
    return target
}

fun Path.readBytes(): ByteArray = fileSystem.read(this) { readByteArray() }

fun Path.readText(): String = fileSystem.read(this) { readUtf8() }

fun Path.writeBytes(bytes: ByteArray) {
    fileSystem.write(this) { write(bytes) }
}

fun Path.writeText(text: String) {
    fileSystem.write(this) { writeUtf8(text) }
}

fun Path.appendText(text: String) {
    fileSystem.appendingSink(this).buffer().use { it.writeUtf8(text) }
}

fun Path.source(): BufferedSource = fileSystem.source(this).buffer()

fun Path.sink(append: Boolean = false): BufferedSink =
    (if (append) fileSystem.appendingSink(this) else fileSystem.sink(this)).buffer()

/** Like BufferedSource.read(): the next byte as 0..255, or -1 at the end. */
fun BufferedSource.readOrEnd(): Int = if (exhausted()) -1 else readByte().toInt() and 0xFF

/** Fills [buffer] as far as the source allows and returns how many bytes were read. */
fun BufferedSource.readUpTo(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset): Int {
    var read = 0
    while (read < length) {
        val count = read(buffer, offset + read, length - read)
        if (count == -1) break
        read += count
    }
    return read
}

/** Copies everything left in this source to [sink] and returns the byte count. */
fun BufferedSource.copyTo(sink: BufferedSink): Long = sink.writeAll(this)

/** Creates an empty file; false when it already exists or cannot be created. */
fun Path.createNewFile(): Boolean = try {
    fileSystem.sink(this, mustCreate = true).close()
    true
} catch (_: IOException) {
    false
}

/** Shrinks or grows the file to [size] bytes. */
fun Path.resize(size: Long) {
    fileSystem.openReadWrite(this).use { it.resize(size) }
}

/** Reads exactly [size] bytes at [offset]; throws EOFException when the file is shorter. */
fun Path.readAt(offset: Long, size: Int): ByteArray = fileSystem.openReadOnly(this).use { handle ->
    val bytes = ByteArray(size)
    var done = 0
    while (done < size) {
        val count = handle.read(offset + done, bytes, done, size - done)
        if (count == -1) throw okio.EOFException("Expected $size bytes at $offset")
        done += count
    }
    bytes
}

/** Bytes free for this app on the volume holding [path], or null when unknown. */
expect fun freeSpaceBytes(path: Path): Long?

/** java.io.File(parent, name): a missing parent leaves [name] relative. */
fun childOf(parent: Path?, name: String): Path = parent?.div(name) ?: pathOf(name)

/** Lowercase hex, the form java code produced with "%02x". */
fun ByteArray.toHex(): String = okio.ByteString.Companion.run { toByteString() }.hex()

private fun FileSystem.canonicalizeOrSelf(path: Path): Path = try {
    canonicalize(path)
} catch (_: IOException) {
    path
}
