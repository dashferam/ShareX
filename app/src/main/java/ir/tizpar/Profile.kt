package ir.tizpar

import android.content.Context
import android.graphics.*
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import androidx.compose.material.icons.rounded.Person
import java.util.Locale

fun t(fa: String, en: String) = if (S.fa) fa else en

fun loadProfile(ctx: Context) {
    val p = ctx.getSharedPreferences("p", 0)
    S.name = p.getString("name", null) ?: android.os.Build.MODEL
    S.lang = p.getString("lang", "auto")!!
    S.glass = p.getBoolean("glass", true)
    S.me = BitmapFactory.decodeFile(File(ctx.filesDir, "me.jpg").path)
}
fun save(ctx: Context, key: String, value: String) = ctx.getSharedPreferences("p", 0).edit().putString(key, value).apply()

fun savePhoto(ctx: Context, uri: Uri) = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
    o.inSampleSize = (minOf(o.outWidth, o.outHeight) / 192).coerceAtLeast(1)
    o.inJustDecodeBounds = false
    val b = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }!!
    val side = minOf(b.width, b.height)
    val small = Bitmap.createScaledBitmap(Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side), 96, 96, true)
    File(ctx.filesDir, "me.jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    S.me = small
}

@Composable
fun Avatar(b: Bitmap?, size: Int) {
    val m = Modifier.size(size.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color.Gray)
    if (b != null) Image(b.asImageBitmap(), null, m, contentScale = ContentScale.Crop) else Box(m, Alignment.Center) { Icon(androidx.compose.material.icons.Icons.Rounded.Person, null) }
}

