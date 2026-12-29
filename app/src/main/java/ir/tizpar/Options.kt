package ir.tizpar

import android.content.Context
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.media.AudioManager
import android.os.*
import android.os.storage.StorageManager
import androidx.compose.runtime.*
import org.json.JSONObject
import java.io.File

/** Settings of sending and receiving, kept across restarts. */
object Opt {
    var ask by mutableStateOf(true)
    var dup by mutableStateOf(Dup.KEEP)
    var sort by mutableStateOf(true)
    var card by mutableStateOf("")        // removable volume path; empty = phone storage
    var folder by mutableStateOf("ShareX")
    var sound by mutableStateOf(true)
    var vibrate by mutableStateOf(true)
    var tone by mutableStateOf(0)

    fun load(c: Context) {
        val p = c.getSharedPreferences("p", 0)
        ask = p.getBoolean("ask", true); sort = p.getBoolean("sort", true)
        dup = runCatching { Dup.valueOf(p.getString("dup", "KEEP")!!) }.getOrDefault(Dup.KEEP)
        card = p.getString("card", "")!!; folder = p.getString("folder", "ShareX")!!
        sound = p.getBoolean("sound", true); vibrate = p.getBoolean("vibrate", true); tone = p.getInt("tone", 0)
    }
    fun save(c: Context) = c.getSharedPreferences("p", 0).edit().putBoolean("ask", ask).putBoolean("sort", sort)
        .putString("dup", dup.name).putString("card", card).putString("folder", folder)
        .putBoolean("sound", sound).putBoolean("vibrate", vibrate).putInt("tone", tone).apply()

    /** Falls back to phone storage when the memory card was removed. */
    fun root(): File {
        val volume = card.takeIf { it.isNotEmpty() && File(it).canWrite() } ?: SD
        return File(volume, WebShare.clean(folder) ?: "ShareX")
    }

    fun cards(c: Context): List<String> = if (Build.VERSION.SDK_INT >= 24)
        c.getSystemService(StorageManager::class.java).storageVolumes.filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }
            .mapNotNull { v -> v.uuid?.let { "/storage/$it" } }
    else emptyList()
}

object Feedback {
    val names get() = listOf(t("صدای سیستم", "System"), t("بوق", "Beep"), t("دوبل", "Double"), t("ملودی", "Melody"))

    fun play(c: Context, tone: Int = Opt.tone) = Thread {
        runCatching {
            if (tone == 0) RingtoneManager.getRingtone(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))?.play()
            else {
                val g = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
                val notes = when (tone) {
                    1 -> listOf(ToneGenerator.TONE_PROP_BEEP to 200)
                    2 -> listOf(ToneGenerator.TONE_PROP_BEEP2 to 350)
                    else -> listOf(ToneGenerator.TONE_DTMF_1 to 120, ToneGenerator.TONE_DTMF_5 to 120, ToneGenerator.TONE_DTMF_9 to 220)
                }
                notes.forEach { (n, ms) -> g.startTone(n, ms); Thread.sleep(ms + 30L) }
                g.release()
            }
        }
    }.start()

    @Suppress("DEPRECATION")
    fun finished(c: Context, ok: Boolean) {
        if (Opt.sound && ok) play(c)
        if (Opt.vibrate) runCatching {
            val v = c.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            val pattern = if (ok) longArrayOf(0, 120, 80, 120) else longArrayOf(0, 500)
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1)) else v.vibrate(pattern, -1)
        }
    }
}

object History {
    private fun file(c: Context) = File(c.filesDir, "history.jsonl")

    @Synchronized fun add(c: Context, r: Record) {
        runCatching {
            val line = JSONObject().put("t", r.time).put("s", r.sent).put("p", r.peer).put("f", r.files)
                .put("b", r.bytes).put("m", r.millis).put("o", r.ok).toString()
            val old = if (file(c).exists()) file(c).readLines() else emptyList()
            file(c).writeText((old + line).takeLast(500).joinToString("\n"))
        }
    }

    @Synchronized fun list(c: Context): List<Record> = runCatching {
        file(c).readLines().mapNotNull { l ->
            runCatching { JSONObject(l).let { Record(it.getLong("t"), it.getBoolean("s"), it.getString("p"), it.getInt("f"), it.getLong("b"), it.getLong("m"), it.getBoolean("o")) } }.getOrNull()
        }.reversed()
    }.getOrDefault(emptyList())

    fun clear(c: Context) { file(c).delete() }
}
