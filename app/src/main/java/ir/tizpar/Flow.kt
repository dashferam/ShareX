package ir.tizpar

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.zxing.BarcodeFormat
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.*
import kotlinx.coroutines.delay

private fun wifiOn(c: Context) = (c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled
fun btOn(c: Context) = runCatching { (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled ?: true }.getOrDefault(false)
private fun gpsOn(c: Context) = (c.getSystemService(Context.LOCATION_SERVICE) as LocationManager).run {
    isProviderEnabled(LocationManager.GPS_PROVIDER) || isProviderEnabled(LocationManager.NETWORK_PROVIDER)
}

@Composable
fun Prepare(back: () -> Unit, next: () -> Unit) {
    val ctx = LocalContext.current
    var state by remember { mutableStateOf(listOf(wifiOn(ctx), btOn(ctx), gpsOn(ctx))) }
    LaunchedEffect(Unit) { while (true) { state = listOf(wifiOn(ctx), btOn(ctx), gpsOn(ctx)); delay(500) } }
    val launch = rememberLauncherForActivityResult(StartActivityForResult()) { }
    fun open(i: Intent) { runCatching { launch.launch(i) } }
    val enableBt = { open(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
    val btPermission = rememberLauncherForActivityResult(RequestPermission()) { ok -> if (ok) enableBt() else open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
    @Suppress("DEPRECATION")
    fun turnOn(i: Int) = when (i) {
        0 -> if (Build.VERSION.SDK_INT >= 29) open(Intent(Settings.Panel.ACTION_WIFI))
            else { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled = true }
        1 -> if (Build.VERSION.SDK_INT >= 31) btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT) else enableBt()
        else -> open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
    }
    val items: List<Pair<ImageVector, String>> = listOf(Icons.Rounded.Wifi to t("وای‌فای", "Wi-Fi"),
        Icons.Rounded.Bluetooth to t("بلوتوث", "Bluetooth"), Icons.Rounded.LocationOn to t("مکان", "Location"))
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.Rounded.Close, t("بستن", "Close")) }
            Text(t("لطفاً این‌ها را روشن کنید", "Please turn these on"), style = MaterialTheme.typography.titleLarge)
        }
        items.forEachIndexed { i, (icon, title) ->
            Row(Modifier.fillMaxWidth().glass(22).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(30.dp), if (state[i]) U.blue else U.ink)
                Text(title, Modifier.weight(1f).padding(horizontal = 12.dp))
                if (state[i]) Check(true) else FilledTonalButton({ turnOn(i) }) { Text(t("روشن کردن", "Turn on")) }
            }
        }
        Button(next, Modifier.fillMaxWidth().height(54.dp), enabled = state.all { it },
            colors = ButtonDefaults.buttonColors(containerColor = U.blue, contentColor = Color.White)) { Text(t("مرحلهٔ بعد", "Next")) }
    }
}

/** Full screen scanner: reads only inside the square and only ShareX codes. */
@Composable
fun Scanner(close: () -> Unit, found: (String) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(ctx.checkSelfPermission(Manifest.permission.CAMERA) == 0) }
    val ask = rememberLauncherForActivityResult(RequestPermission()) { if (it) allowed = true else close() }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val side = minOf(maxWidth, maxHeight) * 0.68f
        val px = with(LocalDensity.current) { side.roundToPx() }
        if (allowed) key(px) {
            val view = remember {
                BarcodeView(ctx).apply {
                    decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
                    framingRectSize = com.journeyapps.barcodescanner.Size(px, px)
                    var done = false
                    decodeContinuous(object : BarcodeCallback {
                        override fun barcodeResult(result: BarcodeResult) {
                            val s = result.text ?: return
                            if (!done && s.startsWith("TP3\n")) { done = true; pause(); found(s) }
                            else if (!done && s.startsWith("TP2\n")) { done = true; pause(); S.msg = t("گیرنده نسخهٔ قدیمی ShareX دارد؛ هر دو باید نسخهٔ ۶ باشند", "The receiver has an old ShareX; both need version 6"); close() }
                            else if (!done && s.contains("ushareit.com", ignoreCase = true)) { done = true; pause(); Probe.qr = s; close() }
                        }
                        override fun possibleResultPoints(resultPoints: MutableList<ResultPoint>) {}
                    })
                }
            }
            DisposableEffect(owner) {
                val o = LifecycleEventObserver { _, e ->
                    if (e == Lifecycle.Event.ON_RESUME) view.resume() else if (e == Lifecycle.Event.ON_PAUSE) view.pause()
                }
                owner.lifecycle.addObserver(o); view.resume()
                onDispose { owner.lifecycle.removeObserver(o); view.pause() }
            }
            AndroidView({ view }, Modifier.fillMaxSize())
        }
        val y by rememberInfiniteTransition(label = "scan").animateFloat(.04f, .96f,
            infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "y")
        Canvas(Modifier.fillMaxSize()) {
            val s = px.toFloat()
            val l = (size.width - s) / 2; val top = (size.height - s) / 2
            val hole = Path().apply { addRoundRect(RoundRect(l, top, l + s, top + s, CornerRadius(48f))) }
            val all = Path().apply { addRect(Rect(Offset.Zero, size)) }
            drawPath(Path.combine(PathOperation.Difference, all, hole), Color.Black.copy(.6f))
            drawPath(hole, U.blue, style = Stroke(8f))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, U.blue.copy(.45f), Color.Transparent), top + s * y - 40, top + s * y + 40),
                Offset(l + 16, top + s * y - 40), Size(s - 32, 80f))
            drawLine(U.blue, Offset(l + 20, top + s * y), Offset(l + s - 20, top + s * y), 6f)
        }
        IconButton(close, Modifier.align(Alignment.TopEnd).safeDrawingPadding()) { Icon(Icons.Rounded.Close, t("بستن", "Close"), tint = Color.White) }
        Text(t("QR گیرنده را داخل کادر بگیرید", "Fit the receiver's QR in the square"), Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(12.dp), color = Color.White)
    }
}
