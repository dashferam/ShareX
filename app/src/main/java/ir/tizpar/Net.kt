package ir.tizpar

import java.lang.Process
import android.app.PendingIntent
import ir.tizpar.transfer.*
import android.content.*
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.*
import android.net.wifi.*
import android.os.*
import androidx.compose.runtime.*
import rikka.shizuku.Shizuku
import java.io.*
import java.net.*
import java.util.UUID

object S {
    var name by mutableStateOf("")
    var glass by mutableStateOf(true)
    var lang by mutableStateOf("auto")
    var me by mutableStateOf<android.graphics.Bitmap?>(null)
    var from by mutableStateOf<Pair<String, android.graphics.Bitmap?>?>(null)
    val fa: Boolean get() = lang == "fa" || (lang == "auto" && java.util.Locale.getDefault().language == "fa")
    var msg by mutableStateOf("")
    var done by mutableStateOf(0L)
    var total by mutableStateOf(0L)
    var qr by mutableStateOf<String?>(null)
    val got = mutableStateListOf<File>()
    val items = mutableStateListOf<Tx>()
    var busy by mutableStateOf(false)
    var waiting by mutableStateOf(false)
    var incoming = false
    var offer by mutableStateOf<Offer?>(null)
}
/** A sender waiting for the user's decision. */
class Offer(val name: String, val photo: android.graphics.Bitmap?, val files: Int, val bytes: Long) {
    private val latch = java.util.concurrent.CountDownLatch(1)
    @Volatile private var yes = false
    fun answer(accept: Boolean) { yes = accept; latch.countDown() }
    /** No answer within a minute counts as "no". */
    fun await() = latch.await(60, java.util.concurrent.TimeUnit.SECONDS) && yes
}
class Tx(val key: String, val label: String, val size: Long, val app: Boolean) {
    var done by mutableStateOf(0L)
    var raw = 0L
}
private var cur: Tx? = null
private var link: java.net.Socket? = null
@Volatile private var cancelled = false
fun cancelTransfer() { cancelled = true; S.offer?.answer(false); runCatching { link?.close() }; stopReceive() }
private fun track(key: String, label: String, size: Long, app: Boolean) {
    cur?.let { it.done = it.raw }
    val x = S.items.find { it.key == key } ?: Tx(key, label, 0, app)
    val y = Tx(key, label, x.size + size, app).also { it.raw = x.raw; it.done = x.raw }
    val i = S.items.indexOf(x)
    if (i < 0) S.items.add(y) else S.items[i] = y
    cur = y
}
class Item(val type: String, val name: String, val size: Long, val res: Pair<Pack, Wire.Opener>? = null, val open: () -> InputStream)

val SD: String get() = Environment.getExternalStorageDirectory().path
val base: String get() = "$SD/ShareX"
val PKG = Regex("[A-Za-z0-9_.]+")

val root by lazy { runCatching { Runtime.getRuntime().exec(arrayOf("su", "-c", "id")).waitFor() == 0 }.getOrDefault(false) }
fun shizuku() = runCatching { Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

fun shell(c: String): Process {
    if (root) return Runtime.getRuntime().exec(arrayOf("su", "-c", c))
    if (shizuku()) {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        return m.invoke(null, arrayOf("sh", "-c", c), null, null) as Process
    }
    return Runtime.getRuntime().exec(arrayOf("sh", "-c", c))
}
fun run(c: String) = shell("$c >/dev/null 2>&1").waitFor() == 0

fun appItems(ctx: Context, pkg: String, withData: Boolean): List<Item> {
    val a = ctx.packageManager.getApplicationInfo(pkg, 0)
    val list = (listOf(a.sourceDir) + (a.splitSourceDirs ?: emptyArray())).map { File(it) }
        .map { f -> Item("A", "$pkg/${f.name}", f.length()) { f.inputStream() } }.toMutableList()
    if (!withData) return list
    val places = mutableListOf("obb" to "$SD/Android/obb", "data" to "$SD/Android/data")
    if (root) places.add("private" to "/data/data")
    for ((kind, parent) in places) {
        val out = shell("du -sk '$parent/$pkg' 2>/dev/null").inputStream.bufferedReader().readText()
        val kb = out.trim().split(Regex("\\s+")).first().toLongOrNull() ?: continue
        list.add(Item("D", "$pkg|$kind", kb * 1024) {
            val p = shell("tar -cf - -C '$parent' '$pkg' 2>/dev/null")
            object : FilterInputStream(p.inputStream) {
                override fun close() { super.close(); check(p.waitFor() == 0) { t("خواندن دیتا کامل نشد (برنامه را ببندید)", "Could not read all data (close the app)") } }
            }
        })
    }
    return list
}

@Volatile private var acc = 0L
private var tick = 0L
private fun count(n: Int) {
    acc += n
    cur?.let { it.raw += n }
    val now = SystemClock.elapsedRealtime()
    if (now - tick > 250) { S.done = acc; cur?.let { it.done = it.raw }; tick = now }
}
private fun countAll(n: Long) {
    var left = n
    while (left > 0) { val step = minOf(left, 1L shl 30).toInt(); count(step); left -= step }
}
private fun pump(i: InputStream, o: DataOutputStream) {
    val b = ByteArray(1 shl 18)
    while (true) { val n = i.read(b); if (n < 0) break; o.writeInt(n); o.write(b, 0, n); count(n) }
    o.writeInt(0)
}
private fun unpump(i: DataInputStream, o: OutputStream) {
    val b = ByteArray(1 shl 18)
    while (true) { val n = i.readInt(); if (n == 0) break; require(n in 1..b.size); i.readFully(b, 0, n); o.write(b, 0, n); count(n) }
}
fun safe(p: String) = p.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/")

fun ips() = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
    .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }

private var server: ServerSocket? = null
private var hotspot: WifiManager.LocalOnlyHotspotReservation? = null

@Suppress("DEPRECATION", "MissingPermission")
fun startReceive(ctx: Context) {
    stopReceive()
    cancelled = false
    val ss = ServerSocket(0); server = ss; S.waiting = true; S.incoming = true
    TransferService.start(ctx)
    val token = UUID.randomUUID().toString().take(8)
    fun show(ssid: String, pass: String) { S.qr = listOf("TP3", token, ss.localPort, ips().joinToString(","), ssid, pass).joinToString("\n") }
    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    val fallback = { S.msg = t("هات‌اسپات خودکار نشد؛ هر دو گوشی را به یک وای‌فای وصل کنید", "Hotspot failed; connect both phones to the same Wi-Fi"); show("", "") }
    if (Build.VERSION.SDK_INT >= 26) runCatching {
        wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                hotspot = r
                Handler(Looper.getMainLooper()).postDelayed({
                    if (server !== ss) return@postDelayed
                    if (Build.VERSION.SDK_INT >= 30) r.softApConfiguration.let { show(it.ssid ?: "", it.passphrase ?: "") }
                    else r.wifiConfiguration?.let { show(it.SSID, it.preSharedKey ?: "") }
                }, 1500)
            }
            override fun onFailed(reason: Int) { fallback() }
        }, Handler(Looper.getMainLooper()))
    }.onFailure { fallback() } else fallback()
    Thread {
        var sock: Socket? = null
        var began = 0L
        var who = ""
        var count = 0
        var ok = false
        try {
            var i: DataInputStream
            var o: DataOutputStream
            // Wait until a sender with the right code is accepted.
            while (true) {
                val s = ss.accept()
                s.soTimeout = 60000
                i = DataInputStream(s.getInputStream().buffered(1 shl 18))
                o = DataOutputStream(s.getOutputStream())
                if (runCatching { i.readUTF() }.getOrNull() != token) { s.close(); continue }
                val total = i.readLong(); count = i.readInt(); who = i.readUTF().take(60)
                val len = i.readInt(); require(len in 0..200_000)
                val pic = ByteArray(len); i.readFully(pic)
                val photo = android.graphics.BitmapFactory.decodeByteArray(pic, 0, len)
                val accepted = !Opt.ask || Offer(who, photo, count, total).let { offer ->
                    S.offer = offer
                    offer.await().also { S.offer = null }
                }
                if (ss.isClosed) { s.close(); return@Thread }
                o.writeByte(if (accepted) 1 else 0); o.flush()
                if (!accepted) { s.close(); continue }
                s.soTimeout = 180000 // the sender may be hashing a large part we already have
                sock = s; link = s; S.items.clear(); cur = null; S.busy = true
                S.qr = null; acc = 0; S.done = 0; S.total = total
                S.from = who to photo
                break
            }
            began = SystemClock.elapsedRealtime()
            S.msg = t("در حال دریافت…", "Receiving…")
            val root = Opt.root()
            listOf(File(base), root).forEach { r -> File(r, ".partial").listFiles()?.forEach {
                if (System.currentTimeMillis() - it.lastModified() > 7 * 86_400_000L) it.delete() } }
            while (true) {
                val type = i.readUTF(); if (type == "END") break
                val name = i.readUTF(); val label = i.readUTF(); val size = i.readLong()
                track(if (type == "F") name else name.substringBefore('/').substringBefore('|'), label, size, type != "F")
                when (type) {
                    "R" -> {
                        Wire.receive(i, o, resourcesDir.apply { mkdirs() }, ::freeSpace, ::count, ::countAll)
                        Library.refresh()
                    }
                    "D" -> {
                        val (pkg, kind) = name.split('|')
                        require(PKG.matches(pkg) && kind in listOf("obb", "data", "private"))
                        if (kind == "private") {
                            File("$base/$pkg").mkdirs()
                            File("$base/$pkg/private.tar").outputStream().use { unpump(i, it) }
                        } else {
                            val dir = File("$base/$pkg/$kind").apply { mkdirs() }
                            val p = ProcessBuilder("sh", "-c", "tar -xf - -C '$dir' >/dev/null 2>&1").start()
                            p.outputStream.use { unpump(i, it) }
                            check(p.waitFor() == 0) { t("ذخیره دیتا ناموفق؛ حافظه را بررسی کنید", "Saving data failed; check storage space") }
                        }
                    }
                    "F", "A" -> {
                        require(size >= 0)
                        val apk = type == "A"
                        val rel = safe(name); require(rel.isNotEmpty())
                        // App packages always stay in ShareX on the phone, where Install and Data expect them.
                        val top = if (apk) File(base) else root
                        val wanted = if (apk) File(top, rel) else Placement.target(top, rel, Opt.sort)
                        val target = Placement.plan(wanted, size, if (apk) Dup.REPLACE else Opt.dup)
                        if (target == null) {
                            o.writeLong(SKIP); o.flush(); countAll(size)
                        } else {
                            val dir = File(top, ".partial").apply { mkdirs(); File(this, ".nomedia").createNewFile() }
                            val part = File(dir, Resume.partName(type, rel, size))
                            val have = part.length().let { if (it > size) 0L else it }
                            if (size - have > dir.usableSpace) {
                                o.writeLong(NO_ROOM); o.flush()
                                throw IOException(t("فضای کافی نیست", "Not enough storage"))
                            }
                            o.writeLong(have); o.flush()
                            countAll(have)
                            Resume.receive(i, part, size, have, ::count)
                            target.parentFile?.mkdirs()
                            if (!part.renameTo(target)) { part.copyTo(target, overwrite = true); part.delete() }
                            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(target.path), null, null)
                            val entry = if (apk) target.parentFile!! else target
                            Handler(Looper.getMainLooper()).post { if (entry !in S.got) S.got.add(entry) }
                        }
                    }
                    else -> throw IOException("unknown item")
                }
            }
            o.writeByte(1); o.flush(); S.done = acc; cur?.let { it.done = it.raw }
            ok = true
            S.msg = t("دریافت کامل شد ✓", "Received ✓")
        } catch (e: ResError) { val x = explain(e.problem, e.detail); S.msg = "${x.title}: ${x.next}" }
        catch (e: Exception) {
            if (sock != null) S.msg = t("انتقال قطع شد: ${e.message}. همان فایل‌ها را دوباره بفرستید تا ادامه پیدا کند.", "Interrupted: ${e.message}. Send the same files again to continue.")
            else if (!ss.isClosed) S.msg = t("خطا: ${e.message}", "Error: ${e.message}")
        }
        finally {
            S.offer = null
            if (began > 0) {
                History.add(ctx, Record(System.currentTimeMillis(), false, who, count, acc, SystemClock.elapsedRealtime() - began, ok))
                Feedback.finished(ctx, ok)
            }
            runCatching { sock?.close() }
            // A newer receive session must not be shut down by this one.
            if (server === ss || server == null) { S.busy = false; stopReceive() }
            Library.refresh()
        }
    }.start()
}
fun stopReceive() { server?.close(); server = null; S.waiting = false; hotspot?.close(); hotspot = null; S.qr = null; S.offer?.answer(false) }

private const val SKIP = -1L
private const val NO_ROOM = -2L

/** Joins the receiver's hotspot when it has one. Returns the network (null = current Wi-Fi) and how to leave it. */
@Suppress("DEPRECATION", "MissingPermission")
private fun join(ctx: Context, ssid: String, pass: String): Pair<Network?, () -> Unit> {
    if (ssid.isEmpty()) return null to {}
    if (Build.VERSION.SDK_INT >= 29) {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(pass).build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val latch = java.util.concurrent.CountDownLatch(1)
        var found: Network? = null
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { if (found == null) { found = n; latch.countDown() } }
            override fun onUnavailable() { latch.countDown() }
        }
        cm.requestNetwork(req, cb)
        val leave = { runCatching { cm.unregisterNetworkCallback(cb) }; Unit }
        var waited = 0
        while (!latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) && !cancelled && waited++ < 120) {}
        if (found == null) { leave(); throw IOException(t("اتصال وای‌فای برقرار نشد", "Wi-Fi connection failed")) }
        return found to leave
    }
    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    wm.isWifiEnabled = true
    val id = wm.addNetwork(WifiConfiguration().apply { SSID = "\"$ssid\""; preSharedKey = "\"$pass\"" })
    wm.disconnect(); wm.enableNetwork(id, true); wm.reconnect()
    Thread.sleep(5000)
    return null to {}
}

private fun key(x: Item) = if (x.type == "F") x.name else x.name.substringBefore('/').substringBefore('|')

private fun sendOne(ctx: Context, q: List<String>, net: Network?, items: List<Item>) {
    var sock: Socket? = null
    for (attempt in 1..5) {
        for (ip in q[3].split(",")) {
            if (cancelled) break
            val s = try { net?.socketFactory?.createSocket() ?: Socket() } catch (e: IOException) {
                throw IOException(t("VPN را خاموش کنید و دوباره بفرستید", "Turn off the VPN and send again"))
            }
            if (runCatching { s.connect(InetSocketAddress(ip, q[2].toInt()), 2500) }.isSuccess) { sock = s; break }
            s.close()
        }
        if (sock != null || cancelled) break
        Thread.sleep(2000)
    }
    val s = checkNotNull(sock) { t("اتصال برقرار نشد", "Could not connect") }
    s.use {
        link = s; S.items.clear(); cur = null
        fun label(x: Item) = x.res?.first?.appName ?: if (x.type == "F") x.name.substringAfterLast('/') else runCatching {
            ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(key(x), 0)).toString() }.getOrDefault(key(x))
        items.forEach { track(key(it), label(it), it.size, it.type != "F") }
        cur = null
        val o = DataOutputStream(s.getOutputStream().buffered(1 shl 18))
        val i = DataInputStream(s.getInputStream())
        val total = items.sumOf { it.size }
        acc = 0; S.done = 0
        o.writeUTF(q[1]); o.writeLong(total); o.writeInt(items.size)
        val photo = File(ctx.filesDir, "me.jpg")
        val pic = if (photo.exists()) photo.readBytes() else ByteArray(0)
        o.writeUTF(S.name); o.writeInt(pic.size); o.write(pic); o.flush()
        S.msg = t("منتظر تأیید گیرنده…", "Waiting for the receiver to accept…")
        s.soTimeout = 75000
        check(i.read() == 1) { t("گیرنده قبول نکرد", "The receiver declined") }
        s.soTimeout = 0
        S.total = total; S.msg = t("در حال ارسال…", "Sending…")
        for (x in items) {
            o.writeUTF(x.type); o.writeUTF(x.name); o.writeUTF(label(x)); o.writeLong(x.size)
            cur = S.items.find { it.key == key(x) }
            val res = x.res
            when {
                res != null -> Wire.send(o, i, res.first, res.second, ::count, ::countAll)
                x.type == "D" -> x.open().use { input -> pump(input, o) }
                else -> {
                    o.flush()
                    val from = i.readLong()
                    check(from != NO_ROOM) { t("گوشی گیرنده جا ندارد", "The receiver is out of storage") }
                    if (from == SKIP) countAll(x.size)
                    else { countAll(from); x.open().use { input -> Resume.send(o, input, x.size, from, ::count) } }
                }
            }
            cur?.let { it.done = it.raw }
        }
        o.writeUTF("END"); o.flush(); S.done = acc
        check(i.read() == 1) { t("گیرنده تأیید نکرد", "Receiver did not confirm") }
    }
}

/** Sends the same selection to each scanned receiver, one after another. */
fun send(ctx: Context, qrs: List<String>, make: () -> List<Item>) {
    val targets = qrs.map { it.split("\n") }.filter { it.size >= 6 && it[0] == "TP3" }
    if (targets.isEmpty()) { S.msg = t("هر دو گوشی باید ShareX نسخهٔ ۶ داشته باشند", "Both phones need ShareX 6"); return }
    if (S.busy) return
    cancelled = false; S.busy = true; S.incoming = false
    S.msg = t("در حال اتصال…", "Connecting…")
    TransferService.start(ctx)
    Thread {
        val failed = mutableListOf<String>()
        try {
            val items = make()
            targets.forEachIndexed { n, q ->
                if (cancelled) return@forEachIndexed
                val began = SystemClock.elapsedRealtime()
                var ok = false
                var leave: () -> Unit = {}
                acc = 0
                try {
                    if (targets.size > 1) S.msg = t("گیرندهٔ ${n + 1} از ${targets.size}", "Receiver ${n + 1} of ${targets.size}")
                    val joined = join(ctx, q[4], q[5]); leave = joined.second
                    sendOne(ctx, q, joined.first, items)
                    ok = true
                } catch (e: Exception) {
                    val why = if (e is ResError) explain(e.problem, e.detail).title else e.message
                    failed += if (targets.size > 1) "${n + 1}: $why" else "$why"
                } finally { leave() }
                History.add(ctx, Record(System.currentTimeMillis(), true, t("گیرنده ${n + 1}", "Receiver ${n + 1}"), items.size, acc, SystemClock.elapsedRealtime() - began, ok))
            }
            S.msg = if (failed.isEmpty() && !cancelled) t("ارسال کامل شد ✓", "Sent ✓")
                else if (cancelled) t("ارسال متوقف شد", "Sending stopped")
                else t("ناموفق: ", "Failed: ") + failed.joinToString("، ")
            Feedback.finished(ctx, failed.isEmpty() && !cancelled)
        } catch (e: Exception) { S.msg = t("خطا: ${e.message}", "Error: ${e.message}") }
        finally { S.busy = false }
    }.start()
}

fun install(ctx: Context, dir: File) = Thread {
    try {
        val pi = ctx.packageManager.packageInstaller
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        pi.openSession(id).use { s ->
            dir.listFiles()!!.filter { it.extension == "apk" }.forEach { f ->
                s.openWrite(f.name, 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getActivity(ctx, id, Intent(ctx, MainActivity::class.java), flags).intentSender)
        }
    } catch (e: Exception) { S.msg = t("خطای نصب: ${e.message}", "Install error: ${e.message}") }
}.start()

fun addData(ctx: Context, pkg: String) = Thread {
    try {
        val uid = ctx.packageManager.getApplicationInfo(pkg, 0).uid
        S.msg = t("در حال آوردن دیتاها روی بازی…", "Adding data to the game…")
        run("am force-stop $pkg")
        for (kind in listOf("obb", "data")) {
            val src = "$base/$pkg/$kind/$pkg"
            if (File(src).exists()) check(run("mkdir -p '$SD/Android/$kind' && rm -rf '$SD/Android/$kind/$pkg' && mv '$src' '$SD/Android/$kind/$pkg'")) {
                t("دسترسی ندارم؛ Shizuku را فعال کنید", "No access; enable Shizuku")
            }
        }
        val tar = File("$base/$pkg/private.tar")
        if (tar.exists() && root) check(run("tar -xf '$tar' -C /data/data && chown -R $uid:$uid /data/data/$pkg && restorecon -R /data/data/$pkg")) { t("دیتای داخلی برنگشت", "Private data was not restored") }
        S.msg = t("دیتا اضافه شد ✓", "Data added ✓")
    } catch (e: PackageManager.NameNotFoundException) { S.msg = t("اول برنامه را نصب کنید", "Install the app first") }
    catch (e: Exception) { S.msg = t("خطا: ${e.message}", "Error: ${e.message}") }
}.start()
