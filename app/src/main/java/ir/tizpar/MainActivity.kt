package ir.tizpar

import android.Manifest.permission.*
import android.content.*
import android.content.pm.*
import android.graphics.Bitmap
import android.location.LocationManager
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.documentfile.provider.DocumentFile
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File

class AppRow(val pkg: String, val label: String, val icon: ImageBitmap, val size: Long)
data class Pick(val uri: Uri, val name: String, val size: Long)
var appCache: List<AppRow> = emptyList()

fun Modifier.glass(r: Int = 20): Modifier {
    val shape = RoundedCornerShape(r.dp)
    val fill = if (S.glass) Brush.verticalGradient(listOf(Color.White.copy(.15f), Color.White.copy(.05f)))
        else SolidColor(Color(0xFF1C1C24))
    val edge = Brush.linearGradient(listOf(Color.White.copy(if (S.glass) .40f else .08f), Color.White.copy(.05f)))
    return clip(shape).background(fill).border(1.dp, edge, shape)
}
fun Modifier.backdrop() = drawWithCache {
    val w = size.width; val h = size.height
    fun blob(c: Long, x: Float, y: Float) = Brush.radialGradient(listOf(Color(c), Color.Transparent), androidx.compose.ui.geometry.Offset(x, y), w)
    val a = blob(0x885B5BF6, 0f, h * .1f); val b = blob(0x7712C2B5, w, h * .55f); val c = blob(0x55D946EF, 0f, h)
    onDrawBehind { drawRect(Color(0xFF101018)); if (S.glass) { drawRect(a); drawRect(b); drawRect(c) } }
}

class MainActivity : ComponentActivity() {
    var needAccess by mutableStateOf(false)
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        loadProfile(this)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val perms = mutableListOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms.add(NEARBY_WIFI_DEVICES)
        if (Build.VERSION.SDK_INT < 30) perms.add(WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT < 33) perms.add(READ_EXTERNAL_STORAGE)
        requestPermissions(perms.toTypedArray(), 1)
        setContent {
            MaterialTheme(darkColorScheme(primary = Color(0xFF6FE7D8))) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (S.fa) LayoutDirection.Rtl else LayoutDirection.Ltr,
                    LocalContentColor provides Color.White
                ) { Box(Modifier.fillMaxSize().backdrop()) { App() } }
            }
        }
    }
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
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> @Suppress("DEPRECATION") i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { startActivity(it) }
            PackageInstaller.STATUS_SUCCESS -> S.msg = t("نصب شد ✓ حالا دیتا را اضافه کنید", "Installed ✓ Now add the data")
            -99 -> {}
            else -> S.msg = t("نصب نشد", "Not installed")
        }
    }
    fun ready(): Boolean {
        if (needAccess) { askAccess(); return false }
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER) && !lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            S.msg = t("مکان را روشن کنید", "Turn on Location"); startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); return false
        }
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
        if (!wm.isWifiEnabled) { S.msg = t("وای‌فای را روشن کنید", "Turn on Wi-Fi"); startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)); return false }
        return true
    }
}

fun gb(n: Long) = if (n >= 1L shl 30) "%.2f GB".format(n / 1073741824.0) else "%.1f MB".format(n / 1048576.0)

fun loadApps(ctx: Context): List<AppRow> {
    val pm = ctx.packageManager
    return pm.getInstalledApplications(0).filter { it.packageName != ctx.packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
        .map { a -> AppRow(a.packageName, pm.getApplicationLabel(a).toString(), pm.getApplicationIcon(a).toBitmap(96, 96).asImageBitmap(),
            (listOf(a.sourceDir) + (a.splitSourceDirs ?: emptyArray())).sumOf { File(it).length() }) }
        .sortedBy { it.label.lowercase() }
}

fun loadMedia(ctx: Context, base: Uri): List<Pick> = runCatching {
    val out = mutableListOf<Pick>()
    ctx.contentResolver.query(base, arrayOf("_id", "_display_name", "_size"), null, null, "date_added DESC")?.use { c ->
        while (c.moveToNext()) out.add(Pick(ContentUris.withAppendedId(base, c.getLong(0)), c.getString(1) ?: "file", c.getLong(2)))
    }
    out
}.getOrDefault(emptyList())

@Suppress("DEPRECATION")
fun thumb(ctx: Context, u: Uri, video: Boolean): Bitmap? = runCatching {
    val cr = ctx.contentResolver
    val id = ContentUris.parseId(u)
    if (Build.VERSION.SDK_INT >= 29) cr.loadThumbnail(u, android.util.Size(200, 200), null)
    else if (video) MediaStore.Video.Thumbnails.getThumbnail(cr, id, MediaStore.Video.Thumbnails.MINI_KIND, null)
    else MediaStore.Images.Thumbnails.getThumbnail(cr, id, MediaStore.Images.Thumbnails.MINI_KIND, null)
}.getOrNull()

@Composable
fun Progress() {
    if (S.total <= 0) return
    var speed by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = S.done
        while (true) {
            kotlinx.coroutines.delay(1000)
            val d = S.done
            speed = (d - last).coerceAtLeast(0); last = d
        }
    }
    val p = (S.done.toFloat() / S.total).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
        Text("${gb(S.done)} / ${gb(S.total)}  •  ${(p * 100).toInt()}%")
        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        Text(gb(speed) + "/s" + if (speed > 0 && S.done < S.total) "  •  " + DateUtils((S.total - S.done) / speed) else "")
    }
}
fun DateUtils(s: Long) = "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)

@Composable
fun MainActivity.App() {
    var screen by remember { mutableStateOf("home") }
    var settings by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("شیر ایکس", "ShareX"), Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            Text("\u2699\uFE0E", Modifier.clickable { settings = true }.padding(8.dp), color = Color.White, fontSize = 30.sp)
        }
        S.from?.let { (name, pic) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Avatar(pic, 32); Text(t("از طرف $name", "From $name"))
            }
        }
        Progress()
        if (S.msg.isNotEmpty()) Text(S.msg)
        when (screen) {
            "home" -> Home { to -> if (ready()) { screen = to; S.total = 0; S.msg = ""; S.from = null; if (to == "receive") startReceive(applicationContext) } }
            "send" -> SendBody(this@App)
            else -> {
                S.qr?.let { q ->
                    val img = remember(q) { BarcodeEncoder().encodeBitmap(q, BarcodeFormat.QR_CODE, 640, 640).asImageBitmap() }
                    Column(Modifier.fillMaxWidth().glass(28).padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(t("فرستنده این کد را اسکن کند", "Let the sender scan this code"))
                        Image(img, "QR", Modifier.padding(top = 12.dp).size(250.dp).clip(RoundedCornerShape(16.dp)))
                    }
                }
                Received(Modifier.weight(1f))
            }
        }
    }
    BackHandler(screen != "home") { if (screen == "receive") stopReceive(); screen = "home" }
    if (settings) SettingsDialog { settings = false }
    if (needAccess) {
        var later by remember { mutableStateOf(false) }
        if (!later) AlertDialog(onDismissRequest = {},
            title = { Text(t("دسترسی به تمام فایل‌ها", "All files access")) },
            text = { Text(t("برای ارسال و دریافت، دسترسی به حافظه را بدهید.", "Grant storage access to send and receive.")) },
            confirmButton = { TextButton({ askAccess() }) { Text(t("دادن دسترسی", "Grant access")) } },
            dismissButton = { TextButton({ later = true }) { Text(t("بعداً", "Later")) } })
    }
}

@Composable
fun MainActivity.Home(go: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().glass(28).padding(vertical = 22.dp), Arrangement.SpaceEvenly) {
        listOf(Triple("send", "↑", 0xFF3B9DF0), Triple("receive", "↓", 0xFF22C7A0)).forEach { (to, arrow, color) ->
            Column(Modifier.clickable { go(to) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(92.dp).clip(CircleShape).background(Color(color).copy(.85f)).border(3.dp, Color.White.copy(.25f), CircleShape), Alignment.Center) {
                    Text(arrow, fontSize = 44.sp)
                }
                Text(if (to == "send") t("ارسال", "Send") else t("دریافت", "Receive"), Modifier.padding(top = 8.dp), color = Color(color))
            }
        }
    }
    TextButton({ runCatching { Shizuku.requestPermission(1) }.onFailure { S.msg = t("اول Shizuku را نصب و روشن کنید", "Install and start Shizuku first") } }) {
        Text(t("Shizuku (فقط برای Android/data)", "Shizuku (only for Android/data)"))
    }
    if (S.got.isNotEmpty()) Text(t("موارد تازه", "Recent"))
    Received(Modifier.fillMaxWidth())
}

@Composable
fun MainActivity.Received(modifier: Modifier) {
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(S.got) { f ->
            Row(Modifier.fillMaxWidth().glass().padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text(if (f.isDirectory) "📦 ${f.name}" else f.name, Modifier.weight(1f), maxLines = 2)
                if (f.isDirectory) {
                    Button({
                        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls())
                            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                        else install(this@Received, f)
                    }) { Text(t("نصب", "Install")) }
                    Button({ addData(applicationContext, f.name) }) { Text(t("دیتا", "Data")) }
                } else Button({ open(f) }) { Text(t("اجرا", "Open")) }
            }
        }
    }
}

@Composable
fun TabsBar(tab: Int, pick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().glass(18).padding(4.dp)) {
        listOf("🕘", "📁", "🎬", "🖼", "APPS", "🎵").forEachIndexed { i, s ->
            Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (i == tab) Color.White.copy(.18f) else Color.Transparent)
                .clickable { pick(i) }.padding(vertical = 10.dp), Alignment.Center) { Text(s, maxLines = 1, fontSize = if (i == 4) 13.sp else 18.sp) }
        }
    }
}

@Composable
fun ColumnScope.SendBody(act: MainActivity) { with(act) {
    var tab by remember { mutableStateOf(4) }
    val apps = remember { mutableStateMapOf<String, Boolean>() }
    val files = remember { mutableStateMapOf<Uri, Pick>() }
    var ask by remember { mutableStateOf<AppRow?>(null) }
    val rows by produceState(appCache) { value = withContext(Dispatchers.IO) { loadApps(applicationContext) }; appCache = value }
    val media by produceState(emptyList<Pick>(), tab, needAccess) {
        value = emptyList()
        val base = when (tab) {
            2 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            3 -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            5 -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> null
        }
        if (base != null) value = withContext(Dispatchers.IO) { loadMedia(applicationContext, base) }
    }
    val docs = rememberLauncherForActivityResult(OpenMultipleDocuments()) { list ->
        list.forEach { u ->
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) files[u] = Pick(u, c.getString(0) ?: "file", c.getLong(1))
            }
        }
    }
    val tree = rememberLauncherForActivityResult(OpenDocumentTree()) { u ->
        fun walk(d: DocumentFile, path: String) {
            if (d.isDirectory) d.listFiles().forEach { walk(it, "$path/${it.name}") } else files[d.uri] = Pick(d.uri, path, d.length())
        }
        u?.let { DocumentFile.fromTreeUri(this, it) }?.let { walk(it, it.name ?: "folder") }
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val qr = r.contents ?: return@rememberLauncherForActivityResult
        val a = apps.toMap(); val f = files.values.toList()
        val ctx = applicationContext
        send(ctx, qr) {
            a.flatMap { appItems(ctx, it.key, it.value) } + f.map { p -> Item("F", p.name, p.size) { ctx.contentResolver.openInputStream(p.uri)!! } }
        }
    }
    TabsBar(tab) { tab = it }
    Box(Modifier.fillMaxWidth().weight(1f)) {
        when (tab) {
            4 -> LazyVerticalGrid(GridCells.Fixed(4), Modifier.fillMaxSize().glass().padding(6.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val all = rows.isNotEmpty() && rows.all { it.pkg in apps }
                    Row(Modifier.clickable { if (all) apps.clear() else rows.forEach { apps.getOrPut(it.pkg) { false } } }.padding(10.dp)) {
                        Text(t("برنامه‌های نصب شده (${rows.size})", "Installed apps (${rows.size})"), Modifier.weight(1f))
                        Text(if (all) "◉" else "○", fontSize = 20.sp)
                    }
                }
                items(rows, key = { it.pkg }) { a ->
                    val sel = apps[a.pkg]
                    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(if (sel != null) Color.White.copy(.18f) else Color.Transparent)
                        .clickable { if (apps.remove(a.pkg) == null) ask = a }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Image(a.icon, null, Modifier.padding(6.dp).size(48.dp))
                            Text(if (sel == false) "✅" else "📦", Modifier.align(Alignment.TopEnd).clickable { ask = a }, fontSize = if (sel == true) 20.sp else 13.sp)
                        }
                        Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                        Text(gb(a.size), fontSize = 10.sp, color = Color.White.copy(.6f))
                    }
                }
            }
            2, 3 -> LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(media, key = { it.uri.toString() }) { m ->
                    val img by produceState<ImageBitmap?>(null, m.uri) { value = withContext(Dispatchers.IO) { thumb(applicationContext, m.uri, tab == 2)?.asImageBitmap() } }
                    Box(Modifier.aspectRatio(1f).glass(10).clickable { if (files.remove(m.uri) == null) files[m.uri] = m }) {
                        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                        if (m.uri in files) Text("✅", Modifier.align(Alignment.TopEnd).padding(6.dp))
                    }
                }
            }
            1 -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ docs.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text(t("انتخاب فایل", "Choose files")) }
                Button({ tree.launch(null) }, Modifier.fillMaxWidth()) { Text(t("انتخاب پوشه", "Choose folder")) }
            }
            else -> LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val list = if (tab == 0) files.values.toList() else media
                items(list) { m ->
                    Row(Modifier.fillMaxWidth().glass(14).clickable { if (files.remove(m.uri) == null) files[m.uri] = m }.padding(12.dp)) {
                        Text(m.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("  " + gb(m.size) + if (m.uri in files) "  ✅" else "", fontSize = 12.sp)
                    }
                }
            }
        }
    }
    val n = apps.size + files.size
    Button({ scan.launch(ScanOptions().setPrompt(t("QR گیرنده را اسکن کنید", "Scan the receiver's QR code")).setOrientationLocked(false)) },
        Modifier.fillMaxWidth().height(52.dp), enabled = n > 0) { Text(t("ارسال ($n)", "Send ($n)")) }
    ask?.let { a ->
        fun choose(data: Boolean) {
            ask = null; apps[a.pkg] = data
            if (data && Build.VERSION.SDK_INT >= 30) Thread {
                if (!root && !shizuku()) S.msg = t("خود برنامه و OBB ارسال می‌شود؛ Android/data بدون Shizuku یا روت نه", "App and OBB are sent; Android/data needs Shizuku or root")
            }.start()
        }
        AlertDialog(onDismissRequest = { ask = null },
            title = { Text(t("ارسال با دیتا؟", "Send with data?")) },
            text = { Text(t("${a.label} کامل با دیتا ارسال شود؟", "Send ${a.label} with its data?")) },
            confirmButton = { TextButton({ choose(true) }) { Text(t("بله", "Yes")) } },
            dismissButton = { TextButton({ choose(false) }) { Text(t("نه", "No")) } })
    }
}
}

fun MainActivity.open(f: File) {
    val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
    val uri = FileProvider.getUriForFile(this, "ir.tizpar.files", f)
    runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        .onFailure { S.msg = t("برنامه‌ای برای باز کردنش نیست", "No app can open this") }
}
