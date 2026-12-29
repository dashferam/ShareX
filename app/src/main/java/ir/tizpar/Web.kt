package ir.tizpar

import java.io.*
import java.net.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class Shared(val name: String, val size: Long, val open: () -> InputStream)

/**
 * Small HTTP server so a computer on the same network can use a browser.
 * Every address contains the 6 digit code; only files picked by the user are served.
 */
class WebShare(val code: String, private val folder: () -> File, private val received: (File) -> Unit) {
    val files = CopyOnWriteArrayList<Shared>()
    private val server = ServerSocket(0)
    val port get() = server.localPort
    private val wrong = AtomicInteger()
    val closed get() = server.isClosed

    fun start() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        Thread {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (e: IOException) { break }
                pool.execute { s.use { runCatching { it.soTimeout = 30000; handle(it) } } }
            }
            pool.shutdown()
        }.start()
    }
    fun stop() = server.close()

    private fun head(i: InputStream): List<String>? {
        val b = ByteArrayOutputStream()
        var end = 0
        while (end < 4) {
            val c = i.read(); if (c < 0 || b.size() > 16384) return null
            b.write(c)
            end = if (c.toChar() == "\r\n\r\n"[end]) end + 1 else if (c == '\r'.code) 1 else 0
        }
        return b.toString("ISO-8859-1").trim().split("\r\n")
    }

    private fun reply(o: OutputStream, status: String, type: String, length: Long, extra: String = "") {
        o.write("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: $length\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n$extra\r\n".toByteArray())
    }
    private fun text(o: OutputStream, status: String, body: String, type: String = "text/plain; charset=utf-8") {
        val b = body.toByteArray(); reply(o, status, type, b.size.toLong()); o.write(b)
    }

    private fun handle(s: Socket) {
        val i = BufferedInputStream(s.getInputStream()); val o = BufferedOutputStream(s.getOutputStream())
        val lines = head(i) ?: return
        val parts = lines[0].split(' '); if (parts.size < 2) return
        val method = parts[0]; val path = parts[1].substringBefore('?'); val query = parts[1].substringAfter('?', "")
        val seg = path.split('/').filter { it.isNotEmpty() }
        if (seg.firstOrNull() != code) {
            // Guessing the code closes the server.
            if (seg.firstOrNull()?.matches(Regex("\\d{6}")) == true && wrong.incrementAndGet() >= 20) stop()
            text(o, "404 Not Found", "Not found")
        } else if (method == "GET" && seg.size == 1) {
            text(o, "200 OK", page(), "text/html; charset=utf-8")
        } else if (method == "GET" && seg.size == 3 && seg[1] == "f") {
            val f = seg[2].toIntOrNull()?.let { files.getOrNull(it) }
            if (f == null) text(o, "404 Not Found", "Not found") else {
                val name = URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")
                f.open().use { input ->
                    reply(o, "200 OK", "application/octet-stream", f.size, "Content-Disposition: attachment; filename*=UTF-8''$name\r\n")
                    input.copyTo(o, 1 shl 16)
                }
            }
        } else if (method == "PUT" && seg.size == 2 && seg[1] == "up") {
            val length = lines.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toLongOrNull()
            val name = clean(URLDecoder.decode(query.substringAfter("name=", "").substringBefore('&'), "UTF-8"))
            if (length == null || length < 0 || name == null) text(o, "400 Bad Request", "Bad request")
            else runCatching { save(i, name, length) }
                .onSuccess { received(it); text(o, "200 OK", "OK") }
                .onFailure { text(o, "500 Internal Server Error", it.message ?: "failed") }
        } else text(o, "404 Not Found", "Not found")
        o.flush()
    }

    private fun save(i: InputStream, name: String, length: Long): File {
        val dir = folder().apply { mkdirs() }
        if (dir.usableSpace < length) throw IOException("no space")
        val tmp = File.createTempFile("web", ".part", dir)
        try {
            var left = length
            val b = ByteArray(1 shl 16)
            tmp.outputStream().use { out ->
                while (left > 0) {
                    val r = i.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (r < 0) throw IOException("upload cut")
                    out.write(b, 0, r); left -= r
                }
            }
            val target = synchronized(this) { Placement.free(File(dir, name)).also { check(tmp.renameTo(it)) { "cannot save" } } }
            return target
        } finally { tmp.delete() }
    }

    private fun html(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(): String {
        val list = files.mapIndexed { n, f -> "<li><a href=\"/$code/f/$n\">${html(f.name)}</a> <small>${"%.1f".format(java.util.Locale.US, f.size / 1048576.0)} MB</small></li>" }.joinToString("")
        return """<!doctype html><html lang="fa" dir="rtl"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>ShareX</title>
<style>body{font-family:sans-serif;background:#090d15;color:#fff;max-width:640px;margin:auto;padding:16px}a{color:#6cb6ff}section{background:#151c2a;border-radius:16px;padding:16px;margin:12px 0}li{margin:10px 0;word-break:break-all}progress{width:100%}</style>
<h1>ShareX</h1><section><h3>دانلود از گوشی</h3><ul>${list.ifEmpty { "<li>هنوز فایلی انتخاب نشده (بعد از انتخاب، صفحه را تازه کنید)</li>" }}</ul></section>
<section><h3>ارسال به گوشی</h3><input type="file" id="f" multiple><progress id="p" value="0" max="1"></progress><div id="s"></div></section>
<script>
f.onchange=async()=>{for(const x of f.files){s.textContent=x.name;
const ok=await new Promise(r=>{const q=new XMLHttpRequest();q.open('PUT','/$code/up?name='+encodeURIComponent(x.name));q.upload.onprogress=e=>p.value=e.loaded/(e.total||1);q.onload=()=>r(q.status==200);q.onerror=()=>r(false);q.send(x)});
if(!ok){s.textContent='ناموفق: '+x.name;return}}s.textContent='همه فرستاده شد';f.value=''}
</script></html>"""
    }

    companion object {
        fun clean(name: String) = name.substringAfterLast('/').substringAfterLast('\\').filter { it >= ' ' }.trim().take(150)
            .takeIf { it.isNotEmpty() && it != "." && it != ".." }
    }
}
