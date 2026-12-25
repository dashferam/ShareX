package ir.tizpar

import java.lang.Process
import android.app.PendingIntent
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
}
class Item(val type: String, val name: String, val size: Long, val open: () -> InputStream)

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
    val now = SystemClock.elapsedRealtime()
    if (now - tick > 250) { S.done = acc; tick = now }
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
    val ss = ServerSocket(0); server = ss
    val token = UUID.randomUUID().toString().take(8)
    fun show(ssid: String, pass: String) { S.qr = listOf("TP", token, ss.localPort, ips().joinToString(","), ssid, pass).joinToString("\n") }
    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    val fallback = { S.msg = t("هات‌اسپات خودکار نشد؛ هر دو گوشی را به یک وای‌فای وصل کنید", "Hotspot failed; connect both phones to the same Wi-Fi"); show("", "") }
    if (Build.VERSION.SDK_INT >= 26) runCatching {
        wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                hotspot = r
                Handler(Looper.getMainLooper()).postDelayed({
                    if (Build.VERSION.SDK_INT >= 30) r.softApConfiguration.let { show(it.ssid ?: "", it.passphrase ?: "") }
                    else r.wifiConfiguration?.let { show(it.SSID, it.preSharedKey ?: "") }
                }, 1500)
            }
            override fun onFailed(reason: Int) { fallback() }
        }, Handler(Looper.getMainLooper()))
    }.onFailure { fallback() } else fallback()
    Thread {
        try {
            var s: Socket; var i: DataInputStream
            while (true) {
                s = ss.accept(); i = DataInputStream(s.getInputStream().buffered(1 shl 18))
                if (i.readUTF() == token) break
                s.close()
            }
            s.soTimeout = 60000
            S.qr = null; acc = 0; S.done = 0; S.total = i.readLong()
            val who = i.readUTF()
            val len = i.readInt(); require(len in 0..200_000)
            val pic = ByteArray(len); i.readFully(pic)
            S.from = who to android.graphics.BitmapFactory.decodeByteArray(pic, 0, len)
            S.msg = t("در حال دریافت…", "Receiving…")
            while (true) {
                val type = i.readUTF(); if (type == "END") break
                val name = i.readUTF()
                if (type == "D") {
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
                } else {
                    val f = File(base, safe(name)); f.parentFile?.mkdirs()
                    f.outputStream().use { unpump(i, it) }
                    val entry = if (type == "A") f.parentFile!! else f
                    Handler(Looper.getMainLooper()).post { if (entry !in S.got) S.got.add(entry) }
                }
            }
            s.getOutputStream().write(1); s.close(); S.done = acc
            S.msg = t("دریافت کامل شد ✓", "Received ✓")
        } catch (e: Exception) { if (!ss.isClosed) S.msg = t("خطا: ${e.message}", "Error: ${e.message}") }
        finally { stopReceive() }
    }.start()
}
fun stopReceive() { server?.close(); server = null; hotspot?.close(); hotspot = null; S.qr = null }

@Suppress("DEPRECATION", "MissingPermission")
fun send(ctx: Context, qr: String, make: () -> List<Item>) {
    val q = qr.split("\n")
    if (q.size < 6 || q[0] != "TP") { S.msg = t("این QR مال شیر ایکس نیست", "This is not a ShareX QR code"); return }
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    var cb: ConnectivityManager.NetworkCallback? = null
    fun go(net: Network?) = Thread {
        try {
            S.msg = t("در حال اتصال…", "Connecting…")
            var sock: Socket? = null
            for (t in 1..5) {
                for (ip in q[3].split(",")) {
                    val s = net?.socketFactory?.createSocket() ?: Socket()
                    if (runCatching { s.connect(InetSocketAddress(ip, q[2].toInt()), 2500) }.isSuccess) { sock = s; break }
                    s.close()
                }
                if (sock != null) break
                Thread.sleep(2000)
            }
            val s = checkNotNull(sock) { t("اتصال برقرار نشد", "Could not connect") }
            val items = make()
            val o = DataOutputStream(s.getOutputStream().buffered(1 shl 18))
            acc = 0; S.done = 0; S.total = items.sumOf { it.size }; S.msg = t("در حال ارسال…", "Sending…")
            o.writeUTF(q[1]); o.writeLong(S.total)
            val photo = File(ctx.filesDir, "me.jpg")
            val pic = if (photo.exists()) photo.readBytes() else ByteArray(0)
            o.writeUTF(S.name); o.writeInt(pic.size); o.write(pic)
            for (it in items) { o.writeUTF(it.type); o.writeUTF(it.name); it.open().use { i -> pump(i, o) } }
            o.writeUTF("END"); o.flush(); S.done = acc
            check(s.getInputStream().read() == 1) { t("گیرنده تأیید نکرد", "Receiver did not confirm") }
            s.close(); S.msg = t("ارسال کامل شد ✓", "Sent ✓")
        } catch (e: Exception) { S.msg = t("خطا: ${e.message}", "Error: ${e.message}") }
        finally { cb?.let { runCatching { cm.unregisterNetworkCallback(it) } } }
    }.start()
    val ssid = q[4]; val pass = q[5]
    if (ssid.isEmpty()) { go(null); return }
    if (Build.VERSION.SDK_INT >= 29) {
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(pass).build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        cb = object : ConnectivityManager.NetworkCallback() {
            var used = false
            override fun onAvailable(n: Network) { if (!used) { used = true; go(n) } }
            override fun onUnavailable() { S.msg = t("اتصال وای‌فای رد شد", "Wi-Fi connection rejected") }
        }
        cm.requestNetwork(req, cb!!)
    } else {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wm.isWifiEnabled = true
        val id = wm.addNetwork(WifiConfiguration().apply { SSID = "\"$ssid\""; preSharedKey = "\"$pass\"" })
        wm.disconnect(); wm.enableNetwork(id, true); wm.reconnect()
        Handler(Looper.getMainLooper()).postDelayed({ go(null) }, 5000)
    }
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
