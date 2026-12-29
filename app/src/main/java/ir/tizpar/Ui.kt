package ir.tizpar

import android.app.usage.StorageStatsManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.*
import android.os.storage.StorageManager
import android.widget.VideoView
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import java.io.File

object U {
    var dark by mutableStateOf(true)
    var dim by mutableStateOf(0.4f)
    var big by mutableStateOf(false)
    var anim by mutableStateOf(true)
    var photo by mutableStateOf<ImageBitmap?>(null)
    var mouse by mutableStateOf(Offset.Unspecified)
    var fly by mutableStateOf<Pair<ImageVector?, Offset>?>(null)
    var flyImage: ImageBitmap? = null
    var target = Offset.Zero
    val ink get() = if (dark) Color.White else Color(0xFF14141C)
    val blue = Color(0xFF1E88FF)
}

fun loadUi(ctx: Context) {
    val p = ctx.getSharedPreferences("p", 0)
    U.dim = p.getFloat("dim", 0.4f); U.big = p.getBoolean("big", false)
    U.anim = p.getBoolean("anim", true)
    U.photo = BitmapFactory.decodeFile(File(ctx.filesDir, "bg.jpg").path)?.asImageBitmap()
}

/** Entrance pop, press bounce and tilt toward the mouse. */
fun Modifier.alive(i: Int = 0, click: (Offset) -> Unit): Modifier = composed {
    val enter = remember { Animatable(if (U.anim) 0f else 1f) }
    LaunchedEffect(Unit) { delay(minOf(i, 20) * 18L); enter.animateTo(1f, spring(0.55f, 380f)) }
    val src = remember { MutableInteractionSource() }
    val down by src.collectIsPressedAsState()
    val press by animateFloatAsState(if (down && U.anim) 0.86f else 1f, spring(0.4f, 600f), label = "press")
    val squash by animateFloatAsState(if (down && U.anim) 1f else 0f, spring(0.28f, 420f), label = "jelly")
    var c by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { c = it.positionInRoot() + Offset(it.size.width / 2f, it.size.height / 2f) }
        .graphicsLayer {
            val grow = press * (0.4f + 0.6f * enter.value); scaleX = grow * (1 + 0.08f * squash); scaleY = grow * (1 - 0.08f * squash)
            alpha = enter.value.coerceIn(0f, 1f); translationY = (1 - enter.value) * 80
            val m = U.mouse
            if (U.anim && m != Offset.Unspecified) {
                rotationY = ((m.x - c.x) / 25).coerceIn(-22f, 22f)
                rotationX = ((c.y - m.y) / 25).coerceIn(-22f, 22f)
            }
        }.clickable(src, null) { click(c) }
}

fun Modifier.trackMouse() = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            val p = e.changes.firstOrNull() ?: continue
            if (p.type == PointerType.Mouse) U.mouse = if (e.type == PointerEventType.Exit) Offset.Unspecified else p.position
        }
    }
}

@Composable
fun Check(on: Boolean, m: Modifier = Modifier) {
    val s by animateFloatAsState(if (on) 1f else 0f, spring(0.45f, 500f), label = "check")
    if (s > 0.01f) Box(m.size(18.dp).scale(s).clip(CircleShape).background(U.blue), Alignment.Center) {
        Icon(Icons.Rounded.Check, null, Modifier.size(13.dp), Color.White)
    }
}

@Composable
fun BoxScope.Flyer() {
    val (icon, from) = U.fly ?: return
    val p = remember(U.fly) { Animatable(0f) }
    LaunchedEffect(U.fly) { p.animateTo(1f, tween(550, easing = FastOutSlowInEasing)); U.fly = null }
    Box(Modifier.align(AbsoluteAlignment.TopLeft).size(44.dp).graphicsLayer {
        val v = p.value
        translationX = from.x + (U.target.x - from.x) * v - size.width / 2
        translationY = from.y + (U.target.y - from.y) * v - size.height / 2 - 260 * v * (1 - v)
        scaleX = 1.2f - 0.8f * v; scaleY = scaleX
    }) {
        val img = U.flyImage
        if (icon == null && img != null) Image(img, null, Modifier.fillMaxSize())
        else Icon(icon ?: Icons.Rounded.Check, null, Modifier.fillMaxSize(), U.blue)
    }
}

fun decode(ctx: Context, u: Uri): ImageBitmap? = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, o) }
    o.inSampleSize = 1
    while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 2560) o.inSampleSize *= 2
    o.inJustDecodeBounds = false
    ctx.contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, o) }?.asImageBitmap()
}.getOrNull()

/** kind: 2 video, 3 photo, 5 music */
@Composable
fun Viewer(item: Pick, kind: Int, close: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = close)
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }) {
        if (kind == 3) {
            var zoom by remember { mutableStateOf(1f) }
            var move by remember { mutableStateOf(Offset.Zero) }
            val img by produceState<ImageBitmap?>(null, item.uri) { value = withContext(Dispatchers.IO) { decode(ctx, item.uri) } }
            fun set(z: Float, m: Offset) { zoom = z.coerceIn(1f, 6f); move = if (zoom == 1f) Offset.Zero else m }
            img?.let {
                Image(it, item.name, Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTransformGestures { _, pan, z, _ -> set(zoom * z, move + pan) } }
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { set(if (zoom > 1f) 1f else 2.5f, Offset.Zero) }) }
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Scroll) set(zoom * if (e.changes.first().scrollDelta.y < 0) 1.2f else 0.83f, move)
                    } } }
                    .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = move.x; translationY = move.y })
            }
        } else {
            var player by remember { mutableStateOf<VideoView?>(null) }
            var pos by remember { mutableStateOf(0) }
            var len by remember { mutableStateOf(0) }
            var playing by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) { while (true) { player?.let { pos = it.currentPosition; len = it.duration.coerceAtLeast(0); playing = it.isPlaying }; delay(300) } }
            AndroidView({ c -> VideoView(c).apply { setVideoURI(item.uri); setOnPreparedListener { start() }; player = this } },
                Modifier.align(Alignment.Center))
            if (kind == 5) Icon(Icons.Rounded.MusicNote, null, Modifier.align(Alignment.Center).size(140.dp), U.blue)
            Column(Modifier.align(Alignment.BottomCenter).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(item.name, color = Color.White, maxLines = 1)
                Slider(pos.toFloat(), { pos = it.toInt(); player?.seekTo(pos) }, valueRange = 0f..maxOf(len, 1).toFloat())
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    IconButton({ player?.run { seekTo(maxOf(currentPosition - 10000, 0)) } }) { Icon(Icons.Rounded.Replay10, "-10", tint = Color.White) }
                    IconButton({ player?.run { if (isPlaying) pause() else start() } }) {
                        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = Color.White)
                    }
                    IconButton({ player?.run { seekTo(currentPosition + 10000) } }) { Icon(Icons.Rounded.Forward10, "+10", tint = Color.White) }
                }
            }
        }
        IconButton(close, Modifier.align(Alignment.TopEnd).safeDrawingPadding()) { Icon(Icons.Rounded.Close, t("بستن", "Close"), tint = Color.White) }
    }
}
