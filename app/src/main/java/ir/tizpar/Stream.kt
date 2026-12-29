package ir.tizpar

import ir.tizpar.transfer.hex
import ir.tizpar.transfer.sha256
import java.io.*
import java.security.MessageDigest

/** Pure transfer rules (no Android types): resume, duplicates, sorting, statistics. */

object Resume {
    private const val CHUNK = 1 shl 18

    /** Sends the bytes after [from], then the SHA-256 of the whole file. */
    fun send(o: DataOutputStream, input: InputStream, size: Long, from: Long, progress: (Int) -> Unit) {
        val d = MessageDigest.getInstance("SHA-256")
        val b = ByteArray(CHUNK)
        var at = 0L
        while (at < size) {
            val limit = if (at < from) from - at else size - at
            val r = input.read(b, 0, minOf(limit, CHUNK.toLong()).toInt())
            if (r < 0) throw IOException("file changed or unreadable")
            if (r == 0) continue
            d.update(b, 0, r)
            if (at >= from) { o.writeInt(r); o.write(b, 0, r); progress(r) }
            at += r
        }
        o.writeInt(0); o.writeUTF(hex(d.digest())); o.flush()
    }

    /** Appends to [part], which already holds [have] bytes. A broken connection leaves [part] for next time. */
    fun receive(i: DataInputStream, part: File, size: Long, have: Long, progress: (Int) -> Unit) {
        val d = MessageDigest.getInstance("SHA-256")
        val b = ByteArray(CHUNK)
        if (have > 0) part.inputStream().use { s -> while (true) { val r = s.read(b); if (r < 0) break; d.update(b, 0, r) } }
        var at = have
        FileOutputStream(part, have > 0).use { out ->
            while (true) {
                val r = i.readInt(); if (r == 0) break
                require(r in 1..CHUNK && at + r <= size) { "bad chunk" }
                i.readFully(b, 0, r); out.write(b, 0, r); d.update(b, 0, r); at += r; progress(r)
            }
        }
        val expected = i.readUTF()
        if (at != size || hex(d.digest()) != expected) { part.delete(); throw IOException("checksum mismatch: ${part.name}") }
    }

    fun partName(type: String, name: String, size: Long) = sha256("$type|$name|$size".byteInputStream()).take(32)
}

enum class Dup { SKIP, REPLACE, KEEP }

object Placement {
    fun category(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp" -> "Images"
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "ts" -> "Videos"
        "mp3", "m4a", "flac", "wav", "ogg", "aac", "opus" -> "Music"
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub" -> "Documents"
        "apk", "xapk", "apks" -> "APK"
        else -> "Others"
    }

    /** Loose files are sorted by type; folders keep their own structure. */
    fun target(root: File, name: String, sort: Boolean) =
        if (sort && '/' !in name) File(root, "${category(name)}/$name") else File(root, name)

    fun free(f: File): File {
        if (!f.exists()) return f
        val dot = f.name.lastIndexOf('.')
        val stem = if (dot > 0) f.name.substring(0, dot) else f.name
        val ext = if (dot > 0) f.name.substring(dot) else ""
        var n = 1
        while (File(f.parentFile, "$stem ($n)$ext").exists()) n++
        return File(f.parentFile, "$stem ($n)$ext")
    }

    /** Where to write, or null to skip. A different file is never silently lost in SKIP mode. */
    fun plan(target: File, size: Long, dup: Dup): File? = when {
        !target.exists() || dup == Dup.REPLACE -> target
        dup == Dup.SKIP && target.length() == size -> null
        else -> free(target)
    }
}

class Record(val time: Long, val sent: Boolean, val peer: String, val files: Int, val bytes: Long, val millis: Long, val ok: Boolean)

object Stats {
    fun total(list: List<Record>, sent: Boolean, since: Long) = list.filter { it.ok && it.sent == sent && it.time >= since }.sumOf { it.bytes }
}
