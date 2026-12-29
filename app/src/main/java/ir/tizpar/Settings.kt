package ir.tizpar

import android.app.usage.StorageStatsManager
import android.os.*
import android.os.storage.StorageManager
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.io.File

/** Liquid entrance whenever [key] changes; only the draw layer animates. */
fun Modifier.flowIn(key: Any): Modifier = composed {
    val a = remember(key) { Animatable(if (U.anim) 0f else 1f) }
    LaunchedEffect(key) { a.animateTo(1f, spring(0.62f, 260f)) }
    graphicsLayer {
        val v = a.value
        alpha = v.coerceIn(0f, 1f); translationY = (1 - v) * 140
        scaleX = 0.94f + 0.06f * v; scaleY = 1.08f - 0.08f * v
    }
}

/** The one card style every settings section uses. */
@Composable
internal fun Group(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth()) {
    Text(title, Modifier.padding(horizontal = 14.dp, vertical = 6.dp), U.ink.copy(.65f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    Column(Modifier.fillMaxWidth().glass(26).padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp), content = content)
}

@Composable
internal fun Line(icon: ImageVector, title: String, end: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(U.blue), Alignment.Center) { Icon(icon, null, Modifier.size(20.dp), Color.White) }
        Text(title, Modifier.weight(1f).padding(horizontal = 12.dp), fontSize = 16.sp, fontWeight = FontWeight.Medium)
        end()
    }

@Composable
fun SettingsScreen(close: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("p", 0)
    val pick = rememberLauncherForActivityResult(GetContent()) { u -> u?.let { savePhoto(ctx, it) } }
    val back = rememberLauncherForActivityResult(GetContent()) { u ->
        u?.let { uri -> runCatching {
            File(ctx.filesDir, "bg.jpg").outputStream().use { o -> ctx.contentResolver.openInputStream(uri)!!.use { it.copyTo(o) } }
            U.photo = decode(ctx, uri)
        } }
    }
    @Composable fun Toggle(icon: ImageVector, title: String, v: Boolean, key: String, set: (Boolean) -> Unit) =
        Line(icon, title) { Switch(v, { set(it); prefs.edit().putBoolean(key, it).apply() }) }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Rounded.Close, t("بستن", "Close")) }
            Text(t("تنظیمات", "Settings"), fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }
        Group(t("پروفایل", "Profile")) {
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.alive { pick.launch("image/*") }) { Avatar(S.me, 76) }
                OutlinedTextField(S.name, { S.name = it.take(30); save(ctx, "name", S.name) }, Modifier.weight(1f).padding(start = 14.dp),
                    label = { Text(t("اسم شما", "Your name")) }, singleLine = true, shape = RoundedCornerShape(18.dp))
            }
        }
        Group(t("ظاهر", "Appearance")) {
            Toggle(Icons.Rounded.BlurOn, t("افکت شیشه‌ای", "Glass effects"), S.glass, "glass") { S.glass = it }
            Toggle(Icons.Rounded.Animation, t("انیمیشن‌ها", "Animations"), U.anim, "anim") { U.anim = it }
            Toggle(Icons.Rounded.GridView, t("منوی بزرگ", "Large menu"), U.big, "big") { U.big = it }
            Line(Icons.Rounded.Image, t("عکس پس‌زمینه", "Background photo")) {
                if (U.photo != null) IconButton({ U.photo = null; File(ctx.filesDir, "bg.jpg").delete() }) { Icon(Icons.Rounded.Delete, t("حذف عکس", "Remove photo")) }
                FilledTonalButton({ back.launch("image/*") }) { Text(t("انتخاب", "Choose")) }
            }
            if (U.photo != null) {
                Text(t("سیاهی پس‌زمینه: ${(U.dim * 100).toInt()}٪", "Background dimming: ${(U.dim * 100).toInt()}%"), fontSize = 14.sp)
                Slider(U.dim, { U.dim = it }, onValueChangeFinished = { prefs.edit().putFloat("dim", U.dim).apply() })
            }
        }
        Group(t("زبان", "Language")) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                listOf("auto" to t("خودکار", "Auto"), "fa" to "فارسی", "en" to "English").forEach { (key, title) ->
                    Box(Modifier.weight(1f).height(44.dp).alive { S.lang = key; save(ctx, "lang", key) }.clip(RoundedCornerShape(16.dp))
                        .background(if (S.lang == key) U.blue else U.ink.copy(.08f)), Alignment.Center) {
                        Text(title, color = if (S.lang == key) Color.White else U.ink)
                    }
                }
            }
        }
        TransferSettings()
        Group("Shizuku") {
            Line(Icons.Rounded.Key, t("دسترسی Android/data", "Android/data access")) {
                FilledTonalButton({ runCatching { rikka.shizuku.Shizuku.requestPermission(1) }.onFailure { S.msg = t("اول Shizuku را نصب و روشن کنید", "Install and start Shizuku first") } }) { Text(t("فعال‌سازی", "Enable")) }
            }
            if (S.msg.isNotEmpty()) Text(S.msg, fontSize = 13.sp)
        }
        StorageCard()
        Spacer(Modifier.height(16.dp))
    }
}

/** Blue card: floating liquid circle on the left, numbers on the right. */
@Composable
private fun StorageCard() {
    val ctx = LocalContext.current
    val (total, free) = remember {
        runCatching {
            val s = ctx.getSystemService(StorageStatsManager::class.java)
            s.getTotalBytes(StorageManager.UUID_DEFAULT) to s.getFreeBytes(StorageManager.UUID_DEFAULT)
        }.getOrElse { StatFs(Environment.getDataDirectory().path).let { it.totalBytes to it.availableBytes } }
    }
    val p = ((total - free).toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)
    val color = when {
        p <= 0.5f -> Color(0xFF22C55E)
        p <= 0.8f -> Color(0xFFFACC15)
        else -> lerp(Color(0xFFFACC15), Color(0xFFEF1C1C), (p - 0.8f) / 0.2f)
    }
    val wave = rememberInfiniteTransition(label = "wave")
    val ph by wave.animateFloat(0f, 6.2832f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "ph")
    val path = remember { Path() }
    fun g(n: Long) = "%.1f GB".format(n / 1e9)
    val rtl = LocalLayoutDirection.current
    val shape = RoundedCornerShape(32.dp)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().clip(shape).background(Brush.linearGradient(listOf(Color(0xFF1E88FF), Color(0xFF0B4FB3))))
            .border(1.dp, Color.White.copy(.35f), shape).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(128.dp).graphicsLayer { if (U.anim) translationY = kotlin.math.sin(ph) * 9 }
                .clip(CircleShape).background(Color(0xFF07182F)).border(3.dp, color, CircleShape), Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val shift = if (U.anim) ph else 0f
                    path.reset(); path.moveTo(0f, size.height)
                    for (i in 0..32) path.lineTo(size.width * i / 32, size.height * (1 - p) + kotlin.math.sin(i / 5f + shift) * size.height * .04f)
                    path.lineTo(size.width, size.height); path.close()
                    drawPath(path, color.copy(.85f))
                }
                Text("${(p * 100).toInt()}%", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            }
            CompositionLocalProvider(LocalLayoutDirection provides rtl, LocalContentColor provides Color.White) {
                Column(Modifier.weight(1f).padding(start = 16.dp), Arrangement.spacedBy(6.dp)) {
                    Text(t("حافظهٔ گوشی", "Phone storage"), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(t("کل: ${g(total)}", "Total: ${g(total)}"))
                    Text(t("پر شده: ${g(total - free)}", "Used: ${g(total - free)}"))
                    Text(t("آزاد: ${g(free)}", "Free: ${g(free)}"))
                }
            }
        }
    }
}
