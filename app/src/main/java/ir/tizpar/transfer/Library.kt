package ir.tizpar.transfer

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import ir.tizpar.Item
import ir.tizpar.S
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

class CardInfo(val stored: Stored, val pkg: String, val name: String, val size: Long, val categories: List<String>,
               val version: String, val icon: ImageBitmap?, val state: State)

class Job(val stage: Int, val done: Long, val total: Long)

/** Received packages shown on the Received Files page. Everything is re-read from disk. */
object Library {
    val cards = mutableStateListOf<CardInfo>()
    val jobs = mutableStateMapOf<String, Job>()
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    fun refresh() { Thread { load() }.start() }

    @Synchronized private fun load() {
        val list = resourcesDir.listFiles().orEmpty().mapNotNull { dir ->
            val st = Stored(dir)
            val p = st.pack() ?: return@mapNotNull null
            var state = st.state()
            // A process that died while copying leaves IMPORTING behind.
            if (state.status == Status.IMPORTING && p.pkg !in running) { st.set(Status.FAILED, Problem.INTERRUPTED); state = st.state() }
            if (state.status == Status.WAITING_TERMUX) ResourceImport.termuxResult(p)?.let {
                if (it.startsWith("OK")) st.set(Status.ADDED) else st.set(Status.FAILED, Problem.COPY_FAILED, it.removePrefix("FAIL "))
                state = st.state()
            }
            val icon = runCatching { Base64.decode(p.icon, Base64.DEFAULT).let { BitmapFactory.decodeStream(ByteArrayInputStream(it)).asImageBitmap() } }.getOrNull()
            CardInfo(st, p.pkg, p.appName, p.size, p.categories, p.versionName, icon, state)
        }.sortedByDescending { it.stored.manifestFile.lastModified() }
        main.post { cards.clear(); cards.addAll(list) }
    }

    /** The one and only path that leads to "added": [ResourceImport.add] returning normally. */
    fun add(ctx: Context, card: CardInfo) {
        val pkg = card.pkg
        if (!running.add(pkg)) return
        jobs[pkg] = Job(0, 0, card.size)
        Thread {
            val st = card.stored
            try {
                st.set(Status.IMPORTING)
                load()
                var last = 0L
                val result = ResourceImport.add(ctx, st) { stage, done, total ->
                    val now = System.currentTimeMillis()
                    if (now - last > 200 || done == total) { last = now; main.post { jobs[pkg] = Job(stage, done, total) } }
                }
                st.set(result)
            } catch (e: ResError) { st.set(Status.FAILED, e.problem, e.detail) }
            catch (e: Exception) { st.set(Status.FAILED, Problem.COPY_FAILED, e.message ?: e.javaClass.simpleName) }
            finally { running.remove(pkg); main.post { jobs.remove(pkg) }; load() }
        }.start()
    }

    fun delete(card: CardInfo) { if (card.pkg !in running) Thread { card.stored.dir.deleteRecursively(); load() }.start() }
    /** Frees the staged copy after a verified import; the card keeps its "added" state. */
    fun freeStaged(card: CardInfo) { Thread { java.io.File(card.stored.dir, "files").deleteRecursively(); load() }.start() }
}

/** Resources the user selected to send, keyed by package name. */
object Outgoing {
    val selected = mutableStateMapOf<String, Pair<Scan, Set<String>>>()
    var scans by mutableStateOf<List<Scan>?>(null)

    fun size(s: Scan, c: Set<String>) = s.entries.filter { Categories.of(it.root, it.path) in c }.sumOf { it.size }

    /** Call [items] from a background thread with a snapshot taken on the main thread. */
    fun items(ctx: Context, snapshot: List<Pair<Scan, Set<String>>>): List<Item> = snapshot.map { (scan, cats) ->
        val pack = ResourceScanner.pack(ctx, scan, cats, S.name)
        Item("R", scan.pkg, pack.first.size, pack) { ByteArray(0).inputStream() }
    }
}
