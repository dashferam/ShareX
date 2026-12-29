package ir.tizpar

import androidx.compose.material.icons.Icons
import ir.tizpar.transfer.*
import androidx.compose.material.icons.rounded.*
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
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

class AppRow(val pkg: String, val label: String, val size: Long)
data class Pick(val uri: Uri, val name: String, val size: Long)
var appCache by mutableStateOf(emptyList<AppRow>())
val iconCache = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()
@Composable
fun AppIcon(pkg: String, m: Modifier) {
    val ctx = LocalContext.current
    val img by produceState(iconCache[pkg], pkg) {
        if (value == null) value = withContext(Dispatchers.IO) { runCatching { ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull() }?.also { iconCache[pkg] = it }
    }
    img?.let { Image(it, null, m) } ?: Box(m)
}

fun Modifier.glass(r: Int = 20): Modifier {
    val shape = RoundedCornerShape(r.dp)
    val fill = if (S.glass) Brush.verticalGradient(listOf(U.ink.copy(.12f), U.ink.copy(.04f)))
        else SolidColor(if (U.dark) Color(0xFF1C1C24) else Color.White)
    val edge = Brush.linearGradient(listOf(U.ink.copy(if (S.glass) .30f else .08f), U.ink.copy(.05f)))
    return clip(shape).background(fill).border(1.dp, edge, shape)
}
fun Modifier.backdrop() = drawBehind { drawRect(if (U.dark) Color(0xFF090D15) else Color(0xFFF2F4FA)) }

class MainActivity : ComponentActivity() {
    var needAccess by mutableStateOf(false)
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        loadProfile(this); loadUi(this); Opt.load(this)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val perms = mutableListOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) { perms.add(NEARBY_WIFI_DEVICES); perms.add(POST_NOTIFICATIONS) }
        if (Build.VERSION.SDK_INT < 30) perms.add(WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT < 33) perms.add(READ_EXTERNAL_STORAGE)
        requestPermissions(perms.toTypedArray(), 1)
        setContent {
            U.dark = androidx.compose.foundation.isSystemInDarkTheme() || (U.photo != null && U.dim > 0.35f)
            SideEffect { androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = !U.dark; isAppearanceLightNavigationBars = !U.dark } }
            MaterialTheme(if (U.dark) darkColorScheme(primary = U.blue, onPrimary = Color.White, surfaceContainerHigh = Color(0xFF151C2A))
                else lightColorScheme(primary = U.blue, surfaceContainerHigh = Color.White)) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (S.fa) LayoutDirection.Rtl else LayoutDirection.Ltr,
                    LocalContentColor provides U.ink
                ) { Box(Modifier.fillMaxSize().backdrop().trackMouse()) {
                    U.photo?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop); Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(U.dim)) }) }
                    App(); OfferDialog(); Flyer()
                } }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        Thread { runCatching { appCache = loadApps(applicationContext) } }.start()
        Library.refresh()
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
        .map { a -> AppRow(a.packageName, pm.getApplicationLabel(a).toString(),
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
    // Returning from the notification goes back to what is running.
    var screen by remember { mutableStateOf(if (S.busy || S.waiting) (if (S.incoming) "receive" else "send") else if (Web.server != null) "web" else "home") }
    var next by remember { mutableStateOf("send") }
    var settings by remember { mutableStateOf(false) }
    if (settings) Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp).flowIn("settings")) { SettingsScreen { settings = false } }
    else Column(Modifier.fillMaxSize().flowIn(screen).safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (screen != "prep" && S.total <= 0) Box(Modifier.fillMaxWidth()) {
            Text("ShareX", Modifier.align(Alignment.Center).padding(top = if (screen == "home") 36.dp else 4.dp), fontSize = if (screen == "home") 46.sp else 24.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            var bluetooth by remember { mutableStateOf(false) }
            if (bluetooth) BluetoothShare { bluetooth = false }
            Box(Modifier.align(AbsoluteAlignment.TopRight).absolutePadding(right = 58.dp).alive { bluetooth = true }.glass(16).padding(10.dp)) { Icon(Icons.Rounded.Bluetooth, t("اشتراک برنامه", "Share app"), Modifier.size(26.dp)) }
            Box(Modifier.align(AbsoluteAlignment.TopRight).alive { settings = true }.glass(16).padding(10.dp)) { Icon(Icons.Rounded.Settings, t("تنظیمات", "Settings"), Modifier.size(26.dp)) }
        }
        if (S.msg.isNotEmpty() && S.total <= 0) Text(S.msg)
        if (S.total > 0 && (screen == "send" || screen == "receive")) Transfer(this@App, screen == "receive") { stopReceive(); S.total = 0; S.msg = ""; S.from = null; screen = "send" }
        else         when (screen) {
            "home" -> Home { to ->
                when {
                    S.busy -> { screen = if (S.incoming) "receive" else "send" }
                    needAccess -> { askAccess() }
                    to == "web" -> { screen = "web" }
                    else -> { next = to; screen = "prep" }
                }
            }
            "web" -> WebScreen { screen = "home" }
            "prep" -> Prepare({ screen = "home" }) { if (ready()) { screen = next; S.total = 0; S.msg = ""; S.from = null; if (next == "receive") startReceive(applicationContext) } }
            "send" -> SendBody(this@App)
            else -> {
                S.qr?.let { q ->
                    val img = remember(q) { BarcodeEncoder().encodeBitmap(q, BarcodeFormat.QR_CODE, 640, 640).asImageBitmap() }
                    Column(Modifier.fillMaxWidth().glass(28).padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(t("فرستنده این کد را اسکن کند", "Let the sender scan this code"))
                        Image(img, "QR", Modifier.padding(top = 12.dp).size(minOf(250, LocalConfiguration.current.screenHeightDp - 190).coerceAtLeast(160).dp).clip(RoundedCornerShape(16.dp)))
                    }
                }
                Received(Modifier.weight(1f))
            }
        }
    }
    BackHandler(screen != "home") { if (screen == "receive" && !S.busy) stopReceive(); if (screen == "web") Web.stop(); screen = "home" }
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
fun MainActivity.Home(go: (String) -> Unit) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
    Spacer(Modifier.height(24.dp))
    SendReceive(go)
    OutlinedButton({ go("web") }, Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Icon(Icons.Rounded.Computer, null); Text(t("  انتقال با کامپیوتر", "  Transfer with a computer"))
    }
    HorizontalDivider(Modifier.padding(vertical = 22.dp), color = U.ink.copy(.2f))
    Text(t("فایل‌های دریافتی", "Received Files"), fontSize = 24.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    if (S.got.isEmpty() && Library.cards.isEmpty()) NothingYet() else Received(Modifier.fillMaxWidth().heightIn(max = 420.dp))
}

@Composable
fun MainActivity.Received(modifier: Modifier) {
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (Library.cards.isNotEmpty()) item { Text(t("منابع بازی و برنامه", "Game & app resources"), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
        items(Library.cards, key = { "res:" + it.pkg }) { ResourceCard(it) }
        items(S.got) { f ->
            Row(Modifier.fillMaxWidth().glass().padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                if (f.isDirectory) Icon(Icons.Rounded.Android, null)
                Text(f.name, Modifier.weight(1f), maxLines = 2)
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
        listOf(Icons.Rounded.History, Icons.Rounded.Folder, Icons.Rounded.Movie, Icons.Rounded.Image, Icons.Rounded.Apps, Icons.Rounded.MusicNote).forEachIndexed { i, s ->
            Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (i == tab) Color.White.copy(.18f) else Color.Transparent)
                .alive(i) { pick(i) }.padding(vertical = 10.dp), Alignment.Center) { Icon(s, null, tint = if (i == tab) U.blue else U.ink) }
        }
    }
}

@Composable
fun ColumnScope.SendBody(act: MainActivity) { with(act) {
    var tab by remember { mutableStateOf(4) }
    val apps = remember { mutableStateMapOf<String, Boolean>() }
    val files = remember { mutableStateMapOf<Uri, Pick>() }
    var ask by remember { mutableStateOf<AppRow?>(null) }
    var query by remember { mutableStateOf("") }
    var view by remember { mutableStateOf<Pair<Pick, Int>?>(null) }
    var tray by remember { mutableStateOf(false) }
    val rows = appCache.filter { it.label.trim().startsWith(query.trim(), ignoreCase = true) }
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
    var scanning by remember { mutableStateOf(false) }
    var browse by remember { mutableStateOf<ir.tizpar.transfer.Supported?>(null) }
    var inbox by remember { mutableStateOf(false) }
    Browse.app = applicationContext
    var multi by remember { mutableStateOf(false) }
    val queue = remember { mutableStateListOf<String>() }
    fun start(targets: List<String>) {
        val a = apps.toMap(); val f = files.values.toList(); val r = Outgoing.selected.values.toList()
        val g = Browse.sel.values.toList()
        val ctx = applicationContext
        send(ctx, targets) {
            a.flatMap { appItems(ctx, it.key, it.value) } + f.map { p -> Item("F", p.name, p.size) { ctx.contentResolver.openInputStream(p.uri)!! } } + Outgoing.items(ctx, r) + Browse.items(g)
        }
    }
    fun onQr(qr: String) {
        scanning = false
        if (!multi) start(listOf(qr))
        else if (queue.none { it.split("\n").getOrNull(1) == qr.split("\n").getOrNull(1) }) queue.add(qr)
    }
    val wide = LocalConfiguration.current.run { screenWidthDp > screenHeightDp }
    @Composable fun Find(mod: Modifier) = OutlinedTextField(query, { query = it }, mod, singleLine = true, shape = RoundedCornerShape(20.dp),
        placeholder = { Text(t("جستجو", "Search")) }, leadingIcon = { Icon(Icons.Rounded.Search, null) })
    if (wide) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Find(Modifier.weight(1f)); Box(Modifier.weight(1.4f)) { TabsBar(tab) { tab = it } }
    } else { Find(Modifier.fillMaxWidth()); TabsBar(tab) { tab = it } }
    val shown = media.filter { it.name.startsWith(query.trim(), ignoreCase = true) }
    fun toggle(m: Pick, at: androidx.compose.ui.geometry.Offset) {
        if (files.remove(m.uri) == null) { files[m.uri] = m; if (U.anim) U.fly = (when (tab) { 2 -> Icons.Rounded.Movie; 3 -> Icons.Rounded.Image; 5 -> Icons.Rounded.MusicNote; else -> Icons.Rounded.Folder }) to at }
    }
    Box(Modifier.fillMaxWidth().weight(1f)) {
        when (tab) {
            4 -> LazyVerticalGrid(GridCells.Adaptive(if (U.big) 108.dp else 78.dp), Modifier.fillMaxSize().glass().padding(6.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val all = rows.isNotEmpty() && rows.all { it.pkg in apps }
                    
                    Row(Modifier.clickable { if (all) apps.clear() else rows.forEach { apps.getOrPut(it.pkg) { false } } }.padding(10.dp)) {
                        Text(t("برنامه‌های نصب شده (${rows.size})", "Installed apps (${rows.size})"), Modifier.weight(1f))
                        Icon(if (all) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null, tint = if (all) U.blue else U.ink)
                    }
                }
                items(rows.size, key = { rows[it].pkg }) { i ->
                    val a = rows[i]
                    val sel = apps[a.pkg]
                    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(if (sel != null) Color.White.copy(.18f) else Color.Transparent)
                        .alive(i) { at -> if (apps.remove(a.pkg) == null) { ask = a; U.flyImage = iconCache[a.pkg]; if (U.anim) U.fly = null to at } }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            AppIcon(a.pkg, Modifier.padding(6.dp).size(if (U.big) 64.dp else 46.dp))
                            Check(sel != null, Modifier.align(Alignment.TopEnd))
                            if (sel == true) Icon(Icons.Rounded.Storage, null, Modifier.align(Alignment.BottomEnd).size(14.dp), U.blue)
                        }
                        Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                        Text(gb(a.size), fontSize = 10.sp, color = Color.White.copy(.6f))
                    }
                }
            }
            2, 3 -> LazyVerticalGrid(GridCells.Adaptive(105.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(shown, key = { it.uri.toString() }) { m ->
                    val img by produceState<ImageBitmap?>(null, m.uri) { value = withContext(Dispatchers.IO) { thumb(applicationContext, m.uri, tab == 2)?.asImageBitmap() } }
                    Box(Modifier.aspectRatio(1f).glass(10).alive { toggle(m, it) }) {
                        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                        Check(m.uri in files, Modifier.align(Alignment.TopEnd).padding(6.dp))
                        if (tab == 2) meta(m.uri)?.time?.takeIf { it.isNotEmpty() }?.let {
                            Text(it, Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(.65f)).padding(horizontal = 5.dp), Color.White, fontSize = 11.sp)
                        }
                        Box(Modifier.align(Alignment.BottomStart).padding(4.dp).clip(CircleShape).background(Color.Black.copy(.55f)).clickable { view = m to tab }.padding(5.dp)) {
                            Icon(if (tab == 2) Icons.Rounded.PlayArrow else Icons.Rounded.Fullscreen, t("باز کردن", "Open"), Modifier.size(20.dp), Color.White)
                        }
                    }
                }
            }
            1 -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ docs.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text(t("انتخاب فایل", "Choose files")) }
                Button({ tree.launch(null) }, Modifier.fillMaxWidth()) { Text(t("انتخاب پوشه", "Choose folder")) }
                Button({ inbox = true }, Modifier.fillMaxWidth()) { Text(t("بسته‌های دریافتی بازی", "Received game packages")) }
            }
            else -> LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val list = if (tab == 0) files.values.toList() else shown
                items(list) { m ->
                    Row(Modifier.fillMaxWidth().glass(14).clickable { toggle(m, U.target.copy(y = U.target.y / 2)) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (tab == 5) Box(Modifier.padding(end = 10.dp).size(52.dp).clip(RoundedCornerShape(12.dp)).background(U.ink.copy(.12f)).clickable { view = m to 5 }, Alignment.Center) {
                            meta(m.uri)?.art?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                                ?: Icon(Icons.Rounded.MusicNote, null, Modifier.size(34.dp))
                            Icon(Icons.Rounded.PlayCircle, t("پخش", "Play"), Modifier.align(Alignment.BottomEnd).size(20.dp), U.blue)
                        }
                        Text(m.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("  " + gb(m.size) + "  ", fontSize = 12.sp)
                        Check(m.uri in files)
                    }
                }
            }
        }
    }
    val n = apps.size + files.size + Outgoing.selected.size + Browse.sel.size
    Row(verticalAlignment = Alignment.CenterVertically) {
    Button({ multi = false; scanning = true },
        Modifier.weight(1f).height(52.dp).onGloballyPositioned { U.target = it.positionInRoot() + androidx.compose.ui.geometry.Offset(it.size.width / 2f, it.size.height / 2f) }, enabled = n > 0 && !S.busy && Browse.ready) { Text(t("ارسال ($n)", "Send ($n)")) }
    IconButton({ multi = true; queue.clear(); scanning = true }, enabled = n > 0 && !S.busy && Browse.ready) { Icon(Icons.Rounded.Groups, t("ارسال به چند نفر", "Send to several")) }
    IconButton({ tray = true }) { Icon(Icons.Rounded.GridView, t("انتخاب‌شده‌ها", "Selected")) }
    }
    if (tray) AlertDialog(onDismissRequest = { tray = false }, confirmButton = { TextButton({ tray = false }) { Text(t("تمام", "Done")) } },
        title = { Text(t("انتخاب‌شده‌ها ($n)", "Selected ($n)")) },
        text = { LazyVerticalGrid(GridCells.Fixed(3), Modifier.heightIn(max = 360.dp)) {
            items(apps.keys.toList()) { k -> Column(Modifier.alive { apps.remove(k) }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AppIcon(k, Modifier.size(44.dp)); Text(appCache.find { it.pkg == k }?.label ?: k, maxLines = 1, fontSize = 11.sp) } }
            items(Outgoing.selected.keys.toList()) { k -> Column(Modifier.alive { Outgoing.selected.remove(k) }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AppIcon(k, Modifier.size(44.dp)); Text(Outgoing.selected[k]?.first?.label ?: k, maxLines = 1, fontSize = 11.sp) } }
            items(files.values.toList()) { f -> Column(Modifier.alive { files.remove(f.uri) }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Description, null, Modifier.size(44.dp)); Text(f.name, maxLines = 1, fontSize = 11.sp) } }
        } })
    ShareitReport()
    browse?.let { g -> FolderBrowser(g, { browse = null }) { browse = null; multi = false; scanning = true } }
    if (inbox) FolderBrowser(null, { inbox = false }) {}
    if (multi && !scanning && queue.isNotEmpty()) AlertDialog(onDismissRequest = { queue.clear() },
        title = { Text(t("${queue.size} گیرنده آماده", "${queue.size} receivers ready")) },
        text = { Text(t("فایل‌ها به ترتیب (پشت سر هم) برای هر گیرنده فرستاده می‌شوند.", "Files are sent to each receiver one after another.")) },
        confirmButton = { Button({ val all = queue.toList(); queue.clear(); start(all) }) { Text(t("ارسال", "Send")) } },
        dismissButton = { TextButton({ scanning = true }) { Text(t("اسکن نفر بعد", "Scan next")) } })
    if (scanning) androidx.compose.ui.window.Dialog({ scanning = false }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { Scanner({ scanning = false }) { onQr(it) } }
    view?.let { (m, k) -> androidx.compose.ui.window.Dialog({ view = null }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { Viewer(m, k) { view = null } } }
    ask?.let { a ->
        fun choose(data: Boolean) {
            ask = null; apps[a.pkg] = data
            if (data && Build.VERSION.SDK_INT >= 30) Thread {
                if (!root && !shizuku()) S.msg = t("خود برنامه و OBB ارسال می‌شود؛ Android/data بدون Shizuku یا روت نه", "App and OBB are sent; Android/data needs Shizuku or root")
            }.start()
        }
        val game = ir.tizpar.transfer.Catalog.of(a.pkg)
        if (game != null) AlertDialog(onDismissRequest = { ask = null },
            title = { Text(a.label) },
            text = { Text(t("این برنامه دارای داده‌ها و فایل‌های قابل‌انتقال است. می‌خواهید آن‌ها را بررسی و انتخاب کنید؟", "This app has transferable data. Browse and select it?")) },
            confirmButton = { TextButton({ ask = null; browse = game }) { Text(t("بررسی داده‌ها", "Browse data")) } },
            dismissButton = { Row {
                TextButton({ choose(false) }) { Text(t("فقط برنامه", "App only")) }
                TextButton({ ask = null }) { Text(t("انصراف", "Cancel")) } } })
        else AlertDialog(onDismissRequest = { ask = null },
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
