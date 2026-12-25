package ir.tizpar

import android.Manifest.permission.*
import android.content.*
import android.content.pm.*
import android.location.LocationManager
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.documentfile.provider.DocumentFile
import com.journeyapps.barcodescanner.*
import com.google.zxing.BarcodeFormat
import rikka.shizuku.Shizuku
import java.io.File

fun Modifier.glass() = fillMaxWidth().background(Color.White.copy(.09f), RoundedCornerShape(22.dp))
    .border(1.dp, Color.White.copy(.18f), RoundedCornerShape(22.dp)).padding(16.dp)

class MainActivity : ComponentActivity() {
    var needAccess by mutableStateOf(false)
    override fun onResume() {
        super.onResume()
        needAccess = if (Build.VERSION.SDK_INT >= 30) !Environment.isExternalStorageManager()
            else checkSelfPermission(WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
    }
    fun askAccess() {
        if (Build.VERSION.SDK_INT >= 30)
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
                .onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        else if (shouldShowRequestPermissionRationale(WRITE_EXTERNAL_STORAGE)) requestPermissions(arrayOf(WRITE_EXTERNAL_STORAGE), 2)
        else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        loadProfile(this)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val perms = mutableListOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms.add(NEARBY_WIFI_DEVICES)
        if (Build.VERSION.SDK_INT < 30) perms.add(WRITE_EXTERNAL_STORAGE)
        requestPermissions(perms.toTypedArray(), 1)
        setContent {
            MaterialTheme(darkColorScheme(primary = Color(0xFF6FE7D8))) {
                CompositionLocalProvider(LocalLayoutDirection provides if (S.fa) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF23235B), Color(0xFF0E3B46))))) {
                        CompositionLocalProvider(LocalContentColor provides Color.White) { App() }
                    }
                }
            }
        }
    }
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> @Suppress("DEPRECATION") i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { startActivity(it) }
            PackageInstaller.STATUS_SUCCESS -> S.msg = t("نصب شد ✓ حالا دیتا را اضافه کنید", "Installed ✓ Now add the data")
            -99 -> {}
            else -> S.msg = t("نصب نشد: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}", "Not installed: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
    fun ready(): Boolean {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            askAccess(); return false
        }
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER) && !lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            S.msg = t("مکان (Location) را روشن کنید", "Turn on Location"); startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); return false
        }
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
        if (!wm.isWifiEnabled) { S.msg = t("وای‌فای را روشن کنید", "Turn on Wi-Fi"); startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)); return false }
        return true
    }
}

fun gb(n: Long) = if (n >= 1L shl 30) t("%.2f گیگ", "%.2f GB").format(n / 1073741824.0) else t("%.1f مگ", "%.1f MB").format(n / 1048576.0)

@Composable
fun MainActivity.App() {
    var screen by remember { mutableStateOf("home") }
    var settings by remember { mutableStateOf(false) }
    val apps = remember { mutableStateMapOf<String, Boolean>() }
    val files = remember { mutableStateListOf<Pair<Uri, String>>() }
    var ask by remember { mutableStateOf<ApplicationInfo?>(null) }
    val installed by produceState(emptyList<ApplicationInfo>()) {
        Thread {
            value = packageManager.getInstalledApplications(0).filter { packageManager.getLaunchIntentForPackage(it.packageName) != null }
                .sortedBy { packageManager.getApplicationLabel(it).toString() }
        }.start()
    }
    val pick = rememberLauncherForActivityResult(OpenMultipleDocuments()) { list ->
        list.forEach { u ->
            val n = contentResolver.query(u, null, null, null, null)?.use { c ->
                c.moveToFirst(); c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) } ?: "file"
            files.add(u to n)
        }
    }
    val tree = rememberLauncherForActivityResult(OpenDocumentTree()) { u ->
        fun walk(d: DocumentFile, path: String) {
            if (d.isDirectory) d.listFiles().forEach { walk(it, "$path/${it.name}") } else files.add(d.uri to path)
        }
        u?.let { DocumentFile.fromTreeUri(this, it) }?.let { walk(it, it.name ?: "folder") }
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val qr = r.contents ?: return@rememberLauncherForActivityResult
        val a = apps.toMap(); val f = files.toList()
        send(applicationContext, qr) {
            a.flatMap { appItems(applicationContext, it.key, it.value) } + f.map { (u, n) ->
                val size = DocumentFile.fromSingleUri(applicationContext, u)?.length() ?: 0L
                Item("F", n, size) { applicationContext.contentResolver.openInputStream(u)!! }
            }
        }
    }
    BackHandler(screen != "home") { if (screen == "receive") stopReceive(); screen = "home" }

    Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("شیر ایکس", "ShareX"), Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            Text("\u2699\uFE0E", Modifier.clickable { settings = true }.padding(8.dp), color = Color.White, fontSize = 30.sp)
        }
        S.from?.let { (name, pic) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Avatar(pic, 32)
                Text(t("از طرف $name", "From $name"))
            }
        }
        if (settings) SettingsDialog { settings = false }
        if (S.total > 0) Column(Modifier.glass()) {
            var speed by remember { mutableStateOf(0L) }
            LaunchedEffect(Unit) {
                var last = S.done
                var time = SystemClock.elapsedRealtime()
                while (true) {
                    kotlinx.coroutines.delay(1000)
                    val now = SystemClock.elapsedRealtime()
                    val d = S.done
                    val v = (d - last).coerceAtLeast(0) * 1000 / (now - time).coerceAtLeast(1)
                    speed = if (speed == 0L || v == 0L) v else (speed + v) / 2
                    last = d; time = now
                }
            }
            val p = (S.done.toFloat() / S.total).coerceIn(0f, 1f)
            Text(t("${gb(S.done)} از ${gb(S.total)}  ،  ${(p * 100).toInt()}٪", "${gb(S.done)} of ${gb(S.total)}, ${(p * 100).toInt()}%"))
            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            if (S.done < S.total) {
                val left = if (speed > 0) (S.total - S.done).coerceAtLeast(0) / speed else -1L
                Text(t("سرعت: %.1f مگابایت بر ثانیه", "Speed: %.1f MB/s").format(speed / 1048576.0))
                if (left >= 0) Text(t("زمان باقی‌مانده: %d:%02d:%02d", "Time left: %d:%02d:%02d").format(left / 3600, left / 60 % 60, left % 60))
            }
        }
        if (S.msg.isNotEmpty()) Text(S.msg)
        when (screen) {
            "home" -> {
                listOf(t("📤  ارسال", "📤  Send") to "send", t("📥  دریافت", "📥  Receive") to "receive").forEach { (title, to) ->
                    Box(Modifier.clickable { if (ready()) { screen = to; S.total = 0; S.msg = ""; S.from = null; if (to == "receive") startReceive(applicationContext) } }.glass().height(110.dp), Alignment.Center) {
                        Text(title, style = MaterialTheme.typography.headlineMedium)
                    }
                }
                TextButton({ runCatching { Shizuku.requestPermission(1) }.onFailure { S.msg = t("اول برنامه Shizuku را نصب و روشن کنید", "Install and start Shizuku first") } }) {
                    Text(t("دسترسی Shizuku برای دیتای بازی‌ها (بدون روت)", "Shizuku access for game data (no root)"))
                }
            }
            "send" -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ pick.launch(arrayOf("image/*", "video/*", "audio/*")) }) { Text(t("عکس و فیلم", "Media")) }
                    Button({ pick.launch(arrayOf("*/*")) }) { Text(t("فایل", "File")) }
                    Button({ tree.launch(null) }) { Text(t("پوشه", "Folder")) }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(installed, key = { it.packageName }) { a ->
                        val icon = remember(a.packageName) { packageManager.getApplicationIcon(a).toBitmap(96, 96).asImageBitmap() }
                        val game = Build.VERSION.SDK_INT >= 26 && a.category == ApplicationInfo.CATEGORY_GAME
                        Row(Modifier.clickable { if (apps.remove(a.packageName) == null) ask = a }.glass(), verticalAlignment = Alignment.CenterVertically) {
                            Image(icon, null, Modifier.size(42.dp))
                            Text("  " + packageManager.getApplicationLabel(a) + if (game) "  📦" else "", Modifier.weight(1f))
                            apps[a.packageName]?.let { Text(if (it) t("✓ با دیتا", "✓ with data") else "✓") }
                        }
                    }
                }
                val n = apps.size + files.size
                Button({ scan.launch(ScanOptions().setPrompt(t("QR گیرنده را اسکن کنید", "Scan the receiver's QR code")).setOrientationLocked(false)) }, Modifier.fillMaxWidth(), enabled = n > 0) { Text(t("ارسال ($n)", "Send ($n)")) }
            }
            else -> {
                S.qr?.let { q ->
                    val img = remember(q) { BarcodeEncoder().encodeBitmap(q, BarcodeFormat.QR_CODE, 640, 640).asImageBitmap() }
                    Text(t("فرستنده این کد را اسکن کند", "Let the sender scan this code"))
                    Image(img, "QR", Modifier.size(260.dp).align(Alignment.CenterHorizontally))
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(S.got) { f ->
                        Column(Modifier.glass()) {
                            Text(if (f.isDirectory) "📦 ${f.name}" else f.name)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (f.isDirectory) {
                                    Button({
                                        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls())
                                            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                                        else install(this@App, f)
                                    }) { Text(t("نصب", "Install")) }
                                    Button({ addData(applicationContext, f.name) }) { Text(t("اضافه کردن دیتا", "Add data")) }
                                } else Button({ open(f) }) { Text(t("اجرا", "Open")) }
                            }
                        }
                    }
                }
            }
        }
    }
    if (needAccess) AlertDialog(onDismissRequest = {},
        title = { Text(t("دسترسی به تمام فایل‌ها", "All files access")) },
        text = { Text(t("برای ارسال و دریافت فایل‌ها، دسترسی به حافظه را به شیر ایکس بدهید.", "Give ShareX storage access to send and receive files.")) },
        confirmButton = { TextButton({ askAccess() }) { Text(t("دادن دسترسی", "Grant access")) } },
        dismissButton = { TextButton({ needAccess = false }) { Text(t("بعداً", "Later")) } })
    ask?.let { a ->
        fun choose(data: Boolean) {
            ask = null
            apps[a.packageName] = data
            if (data && Build.VERSION.SDK_INT >= 30) Thread {
                if (!root && !shizuku()) S.msg = t("بدون Shizuku یا روت، پوشه Android/data ارسال نمی‌شود", "Without Shizuku or root, Android/data is not sent")
            }.start()
        }
        AlertDialog(onDismissRequest = { ask = null },
            title = { Text(t("ارسال با دیتا؟", "Send with data?")) },
            text = { Text(t("می‌خواهید ${packageManager.getApplicationLabel(a)} کامل با دیتا ارسال شود؟", "Send ${packageManager.getApplicationLabel(a)} with all its data?")) },
            confirmButton = { TextButton({ choose(true) }) { Text(t("بله", "Yes")) } },
            dismissButton = { TextButton({ choose(false) }) { Text(t("نه", "No")) } })
    }
}

fun MainActivity.open(f: File) {
    val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
    val uri = FileProvider.getUriForFile(this, "ir.tizpar.files", f)
    runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        .onFailure { S.msg = t("برنامه‌ای برای باز کردنش نیست", "No app can open this") }
}
