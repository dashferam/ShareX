package ir.tizpar

import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.text.DateFormat
import java.util.Date

/** The browser transfer session, alive independently of the screen. */
object Web {
    var server by mutableStateOf<WebShare?>(null)
    var received by mutableStateOf(0)

    fun start(ctx: Context) {
        if (server != null) return
        val app = ctx.applicationContext
        val code = "%06d".format(java.util.Locale.US, java.security.SecureRandom().nextInt(1_000_000))
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        server = runCatching {
            WebShare(code, { Opt.root() }) { f ->
                android.media.MediaScannerConnection.scanFile(app, arrayOf(f.path), null, null)
                History.add(app, Record(System.currentTimeMillis(), false, t("کامپیوتر", "Computer"), 1, f.length(), 0, true))
                main.post { received++; S.got.add(f); Feedback.finished(app, true) }
            }.also { it.start() }
        }.onFailure { S.msg = t("خطا: ${it.message}", "Error: ${it.message}") }.getOrNull()
        received = 0
        if (server != null) TransferService.start(app)
    }
    fun stop() { server?.stop(); server = null }
}

@Composable
fun WebScreen(close: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var addresses by remember { mutableStateOf(ips()) }
    LaunchedEffect(Unit) {
        Web.start(ctx)
        while (true) {
            kotlinx.coroutines.delay(2000)
            addresses = ips()
            if (Web.server?.closed == true) { Web.stop(); S.msg = t("به‌خاطر کدهای اشتباه متوالی خاموش شد", "Stopped after repeated wrong codes"); close() }
        }
    }
    fun leave() { Web.stop(); close() }
    BackHandler { leave() }
    val pick = rememberLauncherForActivityResult(OpenMultipleDocuments()) { list ->
        list.forEach { u ->
            ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) Web.server?.files?.add(Shared(c.getString(0) ?: "file", c.getLong(1)) { ctx.contentResolver.openInputStream(u)!! })
                Unit
            }
        }
    }
    var picked by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { picked = Web.server?.files?.size ?: 0; kotlinx.coroutines.delay(500) } }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
        Text(t("انتقال با کامپیوتر", "Transfer with a computer"), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.fillMaxWidth().glass(24).padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(t("کامپیوتر و گوشی را به یک وای‌فای وصل کنید (یا کامپیوتر را به هات‌اسپات گوشی)، بعد این آدرس را در مرورگر بزنید:",
                "Connect both to the same Wi-Fi (or the computer to this phone's hotspot), then open this address in a browser:"))
            val w = Web.server
            if (w != null && addresses.isNotEmpty()) CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column { addresses.forEach { Text("http://$it:${w.port}/${w.code}", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = U.blue) } }
            } else Text(t("شبکه‌ای پیدا نشد", "No network found"))
            Text(t("ارتباط رمزنگاری نمی‌شود؛ فقط روی شبکهٔ خودتان استفاده کنید.", "The connection is not encrypted; use only on your own network."), fontSize = 12.sp)
        }
        Button({ pick.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text(t("انتخاب فایل برای کامپیوتر ($picked)", "Choose files for the computer ($picked)")) }
        Text(t("دریافت‌شده از کامپیوتر: ${Web.received}", "Received from the computer: ${Web.received}"))
        OutlinedButton({ leave() }, Modifier.fillMaxWidth()) { Text(t("خاموش کردن", "Turn off")) }
    }
}

@Composable
fun OfferDialog() {
    val o = S.offer ?: return
    AlertDialog(onDismissRequest = {},
        title = { Text(t("دریافت فایل؟", "Accept files?")) },
        text = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(o.photo, 52)
            Text(t("«${o.name}» می‌خواهد ${o.files} مورد (${gb(o.bytes)}) بفرستد.", "“${o.name}” wants to send ${o.files} items (${gb(o.bytes)})."))
        } },
        confirmButton = { Button({ o.answer(true) }) { Text(t("قبول", "Accept")) } },
        dismissButton = { TextButton({ o.answer(false) }) { Text(t("رد", "Reject")) } })
}

@Composable
private fun Choices(items: List<String>, selected: Int, pick: (Int) -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        items.forEachIndexed { n, title ->
            Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(RoundedCornerShape(14.dp))
                .background(if (n == selected) U.blue else U.ink.copy(.08f)).clickable { pick(n) }.padding(6.dp), Alignment.Center) {
                Text(title, color = if (n == selected) Color.White else U.ink, fontSize = 13.sp)
            }
        }
    }

@Composable
fun TransferSettings() {
    val ctx = LocalContext.current.applicationContext
    var history by remember { mutableStateOf(false) }
    fun set(change: () -> Unit) { change(); Opt.save(ctx) }
    val cards = remember { Opt.cards(ctx) }
    Group(t("دریافت", "Receiving")) {
        Line(Icons.Rounded.VerifiedUser, t("تأیید قبل از دریافت", "Ask before receiving")) { Switch(Opt.ask, { v -> set { Opt.ask = v } }) }
        Line(Icons.Rounded.Category, t("مرتب‌سازی خودکار بر اساس نوع", "Sort by file type")) { Switch(Opt.sort, { v -> set { Opt.sort = v } }) }
        Text(t("فایل تکراری", "Duplicate files"), fontSize = 14.sp)
        Choices(listOf(t("رد کن", "Skip"), t("جایگزین", "Replace"), t("هر دو", "Keep both")), Opt.dup.ordinal) { n -> set { Opt.dup = Dup.entries[n] } }
        if (Opt.dup == Dup.SKIP) Text(t("فایلِ هم‌نام و هم‌حجم دریافت نمی‌شود.", "Files with the same name and size are not received."), fontSize = 12.sp)
        Text(t("محل ذخیره", "Save location"), fontSize = 14.sp)
        if (cards.isNotEmpty()) Choices(listOf(t("حافظهٔ گوشی", "Phone")) + cards.map { t("کارت حافظه", "Memory card") },
            cards.indexOf(Opt.card) + 1) { n -> set { Opt.card = if (n == 0) "" else cards[n - 1] } }
        OutlinedTextField(Opt.folder, { v -> set { Opt.folder = v.filter { it != '/' && it != '\\' }.take(40) } }, Modifier.fillMaxWidth(),
            label = { Text(t("نام پوشه", "Folder name")) }, singleLine = true)
        Text(t("برنامه‌ها و منابع بازی همیشه در ShareX حافظهٔ گوشی می‌مانند.", "Apps and game resources always stay in ShareX on the phone."), fontSize = 12.sp)
    }
    Group(t("پایان انتقال", "When a transfer ends")) {
        Line(Icons.Rounded.MusicNote, t("صدا", "Sound")) { Switch(Opt.sound, { v -> set { Opt.sound = v } }) }
        if (Opt.sound) Choices(Feedback.names, Opt.tone) { n -> set { Opt.tone = n }; Feedback.play(ctx, n) }
        Line(Icons.Rounded.Vibration, t("لرزش", "Vibration")) { Switch(Opt.vibrate, { v -> set { Opt.vibrate = v } }) }
        Line(Icons.Rounded.History, t("تاریخچه و آمار", "History and statistics")) { FilledTonalButton({ history = true }) { Text(t("دیدن", "View")) } }
    }
    if (history) HistoryDialog { history = false }
}

@Composable
private fun HistoryDialog(close: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var list by remember { mutableStateOf(History.list(ctx)) }
    val month = remember { System.currentTimeMillis() - 30 * 86_400_000L }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT,
        if (S.fa) java.util.Locale.forLanguageTag("fa-IR-u-ca-persian") else java.util.Locale.getDefault()) }
    AlertDialog(onDismissRequest = close, confirmButton = { TextButton(close) { Text(t("بستن", "Close")) } },
        dismissButton = { TextButton({ History.clear(ctx); list = emptyList() }) { Text(t("پاک کردن", "Clear")) } },
        title = { Text(t("تاریخچه و آمار", "History and statistics")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text(t("۳۰ روز اخیر: ${gb(Stats.total(list, true, month))} فرستاده، ${gb(Stats.total(list, false, month))} دریافت",
                    "Last 30 days: ${gb(Stats.total(list, true, month))} sent, ${gb(Stats.total(list, false, month))} received"), fontWeight = FontWeight.Bold)
                if (list.isEmpty()) Text(t("هنوز انتقالی ثبت نشده", "No transfers yet"))
                list.take(100).forEach { r ->
                    Column {
                        Text((if (r.sent) t("ارسال به ", "Sent to ") else t("دریافت از ", "Received from ")) + r.peer +
                            if (r.ok) "" else t(" (ناتمام)", " (incomplete)"), fontSize = 14.sp)
                        Text("${date.format(Date(r.time))}  •  ${r.files} " + t("مورد", "items") + "  •  ${gb(r.bytes)}" +
                            if (r.millis >= 1000 && r.bytes > 0) "  •  ${gb(r.bytes * 1000 / r.millis)}/s" else "", fontSize = 12.sp, color = U.ink.copy(.6f))
                    }
                }
            }
        })
}
