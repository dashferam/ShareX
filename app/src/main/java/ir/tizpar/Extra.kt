package ir.tizpar

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.*

class Meta(val art: ImageBitmap?, val time: String)
private val metas = android.util.LruCache<Uri, Meta>(300)

private fun readMeta(ctx: Context, uri: Uri): Meta {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(ctx, uri)
        val s = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) / 1000
        val time = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
        val art = r.embeddedPicture?.let {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(it, 0, it.size, o)
            o.inSampleSize = maxOf(1, maxOf(o.outWidth, o.outHeight) / 160); o.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(it, 0, it.size, o)?.asImageBitmap()
        }
        Meta(art, time)
    } catch (e: Exception) { Meta(null, "") } finally { runCatching { r.release() } }
}

@Composable
fun meta(uri: Uri): Meta? {
    val ctx = LocalContext.current.applicationContext
    val m by produceState(metas.get(uri), uri) {
        value = metas.get(uri) ?: withContext(Dispatchers.IO) { readMeta(ctx, uri) }.also { metas.put(uri, it) }
    }
    return m
}

/** Sends this app's own APK through the system Bluetooth device picker. */
private fun sendApp(ctx: Context) {
    runCatching {
        val apk = File(ctx.cacheDir, "ShareX.apk")
        File(ctx.applicationInfo.sourceDir).copyTo(apk, overwrite = true)
        val send = Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
            .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(ctx, "ir.tizpar.files", apk))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val bt = ctx.packageManager.queryIntentActivities(send, 0).firstOrNull { it.activityInfo.packageName.contains("bluetooth") }
        if (bt != null) ctx.startActivity(send.setClassName(bt.activityInfo.packageName, bt.activityInfo.name))
        else ctx.startActivity(Intent.createChooser(send, "ShareX"))
    }.onFailure { S.msg = t("خطا: ${it.message}", "Error: ${it.message}") }
}

@Composable
fun BluetoothShare(close: () -> Unit) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(btOn(ctx)) }
    LaunchedEffect(Unit) { while (true) { on = btOn(ctx); delay(500) } }
    val enable = rememberLauncherForActivityResult(StartActivityForResult()) { }
    fun ask() { runCatching { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } }
    val permission = rememberLauncherForActivityResult(RequestPermission()) { ok ->
        if (ok) ask() else runCatching { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
    }
    AlertDialog(onDismissRequest = close, confirmButton = { TextButton(close) { Text(t("بستن", "Close")) } },
        title = { Text(t("اشتراک‌گذاری برنامه با بلوتوث", "Share the app over Bluetooth")) },
        text = {
            Button({
                if (on) sendApp(ctx)
                else if (Build.VERSION.SDK_INT >= 31) permission.launch(Manifest.permission.BLUETOOTH_CONNECT) else ask()
            }, Modifier.fillMaxWidth().height(72.dp), shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = U.blue, contentColor = Color.White)) {
                Icon(Icons.Rounded.Bluetooth, null)
                Text(if (on) t("  ارسال ShareX", "  Send ShareX") else t("  روشن کردن بلوتوث", "  Turn on Bluetooth"), fontSize = 18.sp)
            }
        })
}
