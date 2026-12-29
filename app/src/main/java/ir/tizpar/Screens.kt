package ir.tizpar

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay

@Composable
fun SendReceive(go: (String) -> Unit) {
    val short = LocalConfiguration.current.screenHeightDp < 500
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp)) {
        listOf("send" to Color(0xFF2F6FD6), "receive" to Color(0xFF2F9E68)).forEachIndexed { n, (to, c) ->
            val shape = RoundedCornerShape(36.dp)
            Column(Modifier.weight(1f).height(if (short) 130.dp else 232.dp).alive(n) { go(to) }.clip(shape)
                .background(Brush.verticalGradient(listOf(U.ink.copy(.14f), c.copy(.20f))))
                .border(1.dp, Brush.verticalGradient(listOf(U.ink.copy(.35f), c.copy(.45f))), shape),
                Arrangement.Center, Alignment.CenterHorizontally) {
                Box(Modifier.size(if (short) 64.dp else 96.dp).clip(RoundedCornerShape(28.dp))
                    .background(Brush.linearGradient(listOf(c.copy(.9f), c.copy(.65f)))), Alignment.Center) {
                    Icon(if (n == 0) Icons.Rounded.FileUpload else Icons.Rounded.FileDownload, null, Modifier.fillMaxSize(.65f), Color.White)
                }
                Spacer(Modifier.height(if (short) 8.dp else 26.dp))
                Text(if (n == 0) t("ارسال", "Send") else t("دریافت", "Receive"), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
fun NothingYet() {
    Column(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Icon(Icons.Rounded.Description, null, Modifier.size(110.dp), U.ink.copy(.22f))
            Icon(Icons.Rounded.ArrowCircleDown, null, Modifier.align(Alignment.BottomEnd).size(48.dp), Color(0xFF5E8C74))
        }
        Text(t("هنوز چیزی دریافت نشده!", "Nothing received yet!"), Modifier.padding(top = 14.dp), U.ink.copy(.55f), fontSize = 18.sp)
    }
}

@Composable
private fun Bar(p: Float, m: Modifier) = Box(m.clip(CircleShape).background(U.ink.copy(.18f))) {
    Box(Modifier.fillMaxHeight().fillMaxWidth(p.coerceIn(0f, 1f)).clip(CircleShape).background(U.blue))
}

@Composable
private fun Stat(value: String, label: String, m: Modifier) = Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
    Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    Text(label, fontSize = 12.sp, color = U.ink.copy(.6f))
}

@Composable
fun ColumnScope.Transfer(act: MainActivity, incoming: Boolean, other: () -> Unit) {
    var speed by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = S.done
        while (true) { delay(1000); val d = S.done; speed = (d - last).coerceAtLeast(0); last = d }
    }
    val p = (S.done.toFloat() / S.total.coerceAtLeast(1)).coerceIn(0f, 1f)
    val left = if (speed > 0) (S.total - S.done).coerceAtLeast(0) / speed else 0
    Column(Modifier.fillMaxWidth().glass(30).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Stat("%.1f MB/s".format(speed / 1048576.0), t("سرعت انتقال", "Transfer speed"), Modifier.weight(1f))
            Stat("${(p * 100).toInt()}%", t("پیشرفت کل", "Overall progress"), Modifier.weight(1f))
            Stat("%02d:%02d".format(left / 60, left % 60), t("زمان باقی‌مانده", "Time remaining"), Modifier.weight(1f))
        }
        Bar(p, Modifier.padding(top = 16.dp).fillMaxWidth().height(12.dp))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Avatar(if (incoming) S.from?.second else S.me, 56)
        Column {
            Text((if (incoming) S.from?.first else S.name) ?: "", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(S.msg, fontSize = 13.sp, color = U.ink.copy(.6f))
        }
    }
    if (incoming && !S.busy && (S.got.isNotEmpty() || ir.tizpar.transfer.Library.cards.isNotEmpty())) with(act) { Received(Modifier.weight(1f)) }
    else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(S.items) { x ->
            val part = (x.done.toFloat() / x.size.coerceAtLeast(1)).coerceIn(0f, 1f)
            Row(Modifier.fillMaxWidth().glass(24).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp)) {
                    Icon(if (x.app) Icons.Rounded.Android else Icons.Rounded.Description, null, Modifier.fillMaxSize())
                    if (x.app) AppIcon(x.key, Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(x.label, maxLines = 1, fontWeight = FontWeight.Bold)
                    Text(gb(x.size), fontSize = 12.sp, color = U.ink.copy(.6f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Bar(part, Modifier.weight(1f).height(7.dp))
                        Text("  ${(part * 100).toInt()}%", fontSize = 12.sp)
                    }
                }
                if (S.busy) IconButton({ cancelTransfer() }) { Icon(Icons.Rounded.Close, t("لغو انتقال", "Cancel transfer")) }
            }
        }
    }
    Button(other, Modifier.align(Alignment.CenterHorizontally).fillMaxWidth(.8f).height(56.dp), enabled = !S.busy,
        colors = ButtonDefaults.buttonColors(containerColor = U.blue, contentColor = Color.White)) { Text(t("ارسال فایل‌های دیگر", "Send Other Files"), fontSize = 17.sp) }
}
