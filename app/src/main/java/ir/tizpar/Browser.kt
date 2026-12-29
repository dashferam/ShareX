package ir.tizpar

import android.content.Context
import androidx.compose.ui.platform.LocalContext
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract
import android.net.Uri
import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ir.tizpar.transfer.*
import kotlinx.coroutines.*
import kotlinx.coroutines.Job
import java.io.File

private const val PACKS = "GameResources"
/** [path] is a file path or a SAF document URI; [rel] is the structure kept on the receiver. */
data class Node(val path: String, val dir: Boolean, val size: Long, val name: String = path.substringAfterLast('/'), val rel: String = path.removePrefix("$SD/"))
class Walk(val files: List<Node>, val locked: List<String>) { val size = files.sumOf { it.size } }
class Chosen(val app: String, val dir: Boolean, val walk: Walk?)

object Browse {
    val sel = mutableStateMapOf<String, Chosen>()
    lateinit var app: Context
    val ready get() = sel.values.all { it.walk != null }

    /** Where the system picker should open for a restricted folder. Android decides whether it may be granted. */
    fun initial(rel: String): Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$rel")

    fun filesApp(): String = listOf("com.google.android.documentsui", "com.android.documentsui").firstNotNullOfOrNull { p ->
        runCatching { app.packageManager.getPackageInfo(p, 0).let { "${it.versionName} (target ${it.applicationInfo?.targetSdkVersion})" } }.getOrNull()
    } ?: "?"

    private fun q(p: String) = "'" + p.replace("'", "'\\''") + "'"
    private fun restricted(p: String) = p.startsWith("$SD/Android/data") || p.startsWith("$SD/Android/obb")

    fun saf(p: String) = p.startsWith("content://")

    /** Persisted grants of one app that Android still honours. */
    fun grants(id: String): List<Node> {
        val held = app.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }
        return app.getSharedPreferences("grants", 0).getStringSet(id, emptySet())!!.filter { it in held }.mapNotNull { root(Uri.parse(it)) }
    }
    fun grant(id: String, tree: Uri): Node? {
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val p = app.getSharedPreferences("grants", 0)
        p.edit().putStringSet(id, p.getStringSet(id, emptySet())!! + tree.toString()).apply()
        return root(tree)
    }
    private fun root(tree: Uri): Node? = runCatching {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        app.contentResolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)!!.use { c ->
            check(c.moveToFirst())
            val name = c.getString(0) ?: "folder"
            val rel = if (tree.authority == "com.android.externalstorage.documents") DocumentsContract.getTreeDocumentId(tree).substringAfter(':')
                else "_provider/${tree.authority}/$name"
            Node(doc.toString(), true, 0, name, rel)
        }
    }.getOrNull()

    private fun safList(n: Node): List<Node>? = runCatching {
        val u = Uri.parse(n.path)
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(u, DocumentsContract.getDocumentId(u))
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        app.contentResolver.query(kids, cols, null, null, null)?.use { c ->
            val out = mutableListOf<Node>()
            while (c.moveToNext()) {
                val doc = DocumentsContract.buildDocumentUriUsingTree(u, c.getString(0))
                val name = c.getString(1) ?: continue
                val dir = c.getString(2) == Document.MIME_TYPE_DIR
                var size = if (dir) 0L else if (c.isNull(3)) -1L else c.getLong(3)
                if (size < 0) size = runCatching { app.contentResolver.openFileDescriptor(doc, "r")!!.use { it.statSize } }.getOrDefault(-1L)
                out.add(Node(doc.toString(), dir, size, name, "${n.rel}/$name"))
            }
            out
        }
    }.getOrNull()

    /** Real directory content, or null when Android does not let us read it. */
    fun list(n: Node): List<Node>? {
        if (saf(n.path)) return safList(n)
        val p = n.path
        if (restricted(p) && (root || shizuku())) return runCatching {
            val pr = shell("test -r ${q(p)} && find ${q(p)} -mindepth 1 -maxdepth 1 -exec stat -c '%F|%s|%n' {} +")
            val out = pr.inputStream.bufferedReader().readLines()
            if (pr.waitFor() != 0) null else out.mapNotNull {
                val x = it.split('|', limit = 3)
                if (x.size < 3 || x[0] == "symbolic link") null else Node(x[2], x[0] == "directory", x[1].toLongOrNull() ?: 0)
            }
        }.getOrNull()
        val all = File(p).listFiles()
        // Android may answer with an empty list for a protected folder, so that is not proof it is empty.
        if (restricted(p) && all.isNullOrEmpty()) return null
        return all?.map { Node(it.path, it.isDirectory, if (it.isFile) it.length() else 0) }
    }

    fun walk(n: Node, alive: () -> Boolean = { true }, progress: (Int) -> Unit = {}): Walk {
        val files = mutableListOf<Node>(); val locked = mutableListOf<String>()
        fun go(x: Node, depth: Int) {
            if (!alive()) throw CancellationException()
            if (!x.dir) { if (x.size < 0) locked.add(x.rel) else { files.add(x); if (files.size % 100 == 0) progress(files.size) }; return }
            val c = if (depth > 30) null else list(x)
            if (c == null) locked.add(x.rel) else c.forEach { go(it, depth + 1) }
        }
        go(n, 0)
        return Walk(files, locked)
    }

    /** Goes through the normal "F" path of the transfer engine: resume, SHA-256 and folder structure included. */
    fun items(snapshot: List<Chosen>): List<Item> = snapshot.flatMap { c ->
        c.walk?.files.orEmpty().map { f ->
            Item("F", "$PACKS/${c.app}/${f.rel}", f.size) {
                if (saf(f.path)) app.contentResolver.openInputStream(Uri.parse(f.path))!!
                else if (File(f.path).canRead()) File(f.path).inputStream() else shell("cat ${q(f.path)}").inputStream
            }
        }
    }.distinctBy { it.name }

    /** Copies received files back to their original location and checks each one. */
    fun import(files: List<Node>, base: String): Pair<Int, List<String>> {
        var ok = 0; val failed = mutableListOf<String>()
        files.forEach { f ->
            val rel = f.path.removePrefix("$base/").substringAfter('/')
            if (rel.startsWith("_provider/")) { failed.add(rel); return@forEach }
            val to = File(SD, rel)
            val done = runCatching {
                if (restricted(to.path) && (root || shizuku()))
                    run("mkdir -p ${q(to.parent!!)} && cp ${q(f.path)} ${q(to.path)} && [ \$(stat -c %s ${q(to.path)}) = ${f.size} ]")
                else { to.parentFile?.mkdirs(); File(f.path).copyTo(to, overwrite = true); to.length() == f.size }
            }.getOrDefault(false)
            if (done) ok++ else failed.add(rel)
        }
        return ok to failed
    }
}

private fun roots(app: Supported) = app.packages.flatMap { listOf("$SD/Android/data/$it", "$SD/Android/obb/$it", "$SD/Android/media/$it").filter { _ -> runCatching { Browse.app.packageManager.getApplicationInfo(it, 0) }.isSuccess } }
    .filter { !it.contains("/Android/media/") || File(it).exists() }
    .let { found ->
        val extra = when (app.kind) {
            Kind.POJAV -> listOf("$SD/games/PojavLauncher")
            Kind.TERMUX -> listOf("$base/TermuxExport")
            else -> emptyList()
        }
        (found + extra.filter { File(it).exists() } + SD)
    }

/** [app] = null browses the received packages; [send] is then unused. */
@Composable
fun FolderBrowser(app: Supported?, close: () -> Unit, send: () -> Unit) {
    val received = app == null
    val packs = remember { File(Opt.root(), PACKS).path }
    Browse.app = LocalContext.current.applicationContext
    val tops = remember { mutableStateListOf<Node>().apply {
        if (app == null) add(Node(packs, true, 0)) else { val held = Browse.grants(app.id); addAll(held); addAll(roots(app).map { Node(it, true, 0) }.filter { n -> held.none { it.rel == n.rel } }) }
    } }
    val stack = remember { mutableStateListOf<Node>() }
    var scan by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    val kids = remember { mutableStateMapOf<String, List<Node>?>() }
    val open = remember { mutableStateMapOf<String, Boolean>() }
    val sizes = remember { mutableStateMapOf<String, Walk>() }
    val picked = remember { mutableStateMapOf<String, Chosen>() }
    val sel = if (received) picked else Browse.sel
    var query by remember { mutableStateOf("") }
    var report by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current

    fun load(n: Node) { if (n.path !in kids) scope.launch { kids[n.path] = withContext(Dispatchers.IO) { Browse.list(n) } } }
    /** Scans every location of this app, except the whole storage, without opening folders by hand. */
    fun scanAll() {
        scan?.cancel()
        scan = scope.launch {
            val targets = tops.filter { it.path != SD }
            targets.forEachIndexed { i, n ->
                progress = "${i + 1}/${targets.size}: ${n.name}"
                sizes[n.path] = withContext(Dispatchers.IO) {
                    Browse.walk(n, { isActive }) { progress = "${i + 1}/${targets.size}: ${n.name} · $it" }
                }
            }
            progress = ""; scan = null
        }
    }
    LaunchedEffect(Unit) { if (!received) scanAll() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null && app != null) {
            val node = runCatching { Browse.grant(app.id, u) }.getOrNull()
            if (node == null) report = t("مجوز دائمی ذخیره نشد", "Permission could not be persisted")
            else { tops.removeAll { it.path == node.path || it.rel == node.rel }; tops.add(0, node); kids.remove(node.path); scanAll() }
        }
    }
    fun inside(p: String, parent: String) = p.startsWith("$parent/")
    fun check(n: Node) {
        if (sel.remove(n.path) != null) return
        sel.keys.filter { inside(it, n.path) }.forEach { sel.remove(it) }
        val id = app?.id ?: ""
        sel[n.path] = Chosen(id, n.dir, null)
        scope.launch {
            val w = withContext(Dispatchers.IO) { Browse.walk(n) }
            if (n.path in sel) { sel[n.path] = Chosen(id, n.dir, w); if (n.dir) sizes[n.path] = w }
        }
    }

    val rows = mutableListOf<Pair<Node, Int>>()
    fun add(n: Node, depth: Int) {
        rows.add(n to depth)
        if (open[n.path] == true) kids[n.path].orEmpty().sortedWith(compareBy({ !it.dir }, { it.name.lowercase() })).forEach { add(it, depth + 1) }
    }
    val here = stack.lastOrNull()
    if (here == null) tops.forEach { add(it, 0) }
    else kids[here.path].orEmpty().sortedWith(compareBy({ !it.dir }, { it.name.lowercase() })).forEach { add(it, 0) }
    val shown = if (query.isBlank()) rows else
        (kids.values.filterNotNull().flatten().distinctBy { it.path }.filter { it.name.contains(query.trim(), true) }.map { it to 0 })

    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ if (stack.isEmpty()) close() else stack.removeAt(stack.lastIndex) }) { Text(if (here == null) t("بستن", "Close") else t("بالا", "Up")) }
                    Text(app?.title ?: t("بسته‌های دریافتی", "Received packages"), Modifier.weight(1f))
                    if (app?.kind == Kind.TERMUX) TextButton({ clip.setText(AnnotatedString(TermuxScripts.EXPORT)); report = t("اسکریپت خروجی کپی شد؛ در Termux اجرا کنید", "Export script copied; run it in Termux") }) { Text(t("اسکریپت خروجی", "Export script")) }
                }
                Text(here?.let { if (Browse.saf(it.path)) it.rel else it.path } ?: "", fontSize = 11.sp)
                if (!received) Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ picker.launch(null) }) { Text(t("افزودن پوشه (SAF)", "Add folder (SAF)")) }
                    TextButton({ if (scan == null) scanAll() else { scan?.cancel(); scan = null; progress = t("اسکن لغو شد؛ نتیجه ناقص است", "Scan cancelled; results are partial") } }) {
                        Text(if (scan == null) t("اسکن دوباره", "Rescan") else t("لغو اسکن", "Cancel scan"))
                    }
                }
                if (!received) Text(t("Android ${android.os.Build.VERSION.RELEASE} · برنامه Files سیستم: ${Browse.filesApp()}", "Android ${android.os.Build.VERSION.RELEASE} · System Files app: ${Browse.filesApp()}"), fontSize = 10.sp)
                if (progress.isNotEmpty()) Text(progress, fontSize = 11.sp)
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(t("جستجو در پوشه‌های بازشده", "Search opened folders")) })
                LazyColumn(Modifier.weight(1f)) {
                    items(shown, key = { it.first.path }) { (n, depth) ->
                        val byParent = sel.keys.any { inside(n.path, it) }
                        val locked = n.dir && n.path in kids && kids[n.path] == null
                        Row(Modifier.fillMaxWidth().padding(start = (depth * 14).dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(n.path in sel || byParent, { check(n) }, enabled = !byParent && !locked)
                            if (n.dir) TextButton({ load(n); open[n.path] = open[n.path] != true }, contentPadding = PaddingValues(0.dp)) { Text(if (open[n.path] == true) "▼" else "◀") }
                            Column(Modifier.weight(1f).clickable { if (n.dir) { load(n); stack.add(n); query = "" } else check(n) }) {
                                val label = if (received && File(n.path).parent == packs && !Browse.saf(n.path)) Catalog.all.find { it.id == n.name }?.title ?: n.name else n.name
                                Text((if (n.dir) "📁 " else "📄 ") + label)
                                if (depth == 0 && here == null || query.isNotBlank()) Text(n.path, fontSize = 10.sp, maxLines = 2)
                                sizes[n.path]?.let { Text(t("${it.files.size} فایل · ${it.locked.size} محدود", "${it.files.size} files · ${it.locked.size} blocked"), fontSize = 11.sp) }
                                val blocked = locked || sizes[n.path]?.locked?.contains(n.rel) == true
                                if (blocked && !received && !Browse.saf(n.path) && (n.rel.startsWith("Android/data/") || n.rel.startsWith("Android/obb/")))
                                    TextButton({ runCatching { picker.launch(Browse.initial(n.rel)) }.onFailure { report = it.message ?: "picker error" } }) {
                                        Text(t("درخواست دسترسی از سیستم", "Ask Android for access"))
                                    }
                                if (locked) Text(t("دسترسی نیست: اندروید این پوشه را محدود کرده (Shizuku یا روت لازم است) یا وجود ندارد", "No access: restricted by Android (needs Shizuku or root) or missing"), fontSize = 11.sp)
                            }
                            val w = sizes[n.path]
                            if (!n.dir) Text(gb(n.size), fontSize = 11.sp)
                            else TextButton({ scope.launch { sizes[n.path] = withContext(Dispatchers.IO) { Browse.walk(n) } } }) {
                                Text(if (w == null) t("اندازه؟", "Size?") else gb(w.size) + if (w.locked.isEmpty()) "" else " +؟", fontSize = 11.sp)
                            }
                        }
                    }
                }
                val walks = sel.values.mapNotNull { it.walk }
                val locked = (walks.flatMap { it.locked } + sizes.values.flatMap { it.locked } + kids.filterValues { it == null }.keys).distinct()
                Text(t("فایل: ${walks.sumOf { it.files.size }} · پوشه: ${sel.values.count { it.dir }} · حجم: ${gb(walks.sumOf { it.size })} · غیرقابل‌دسترس: ${locked.size}",
                    "Files: ${walks.sumOf { it.files.size }} · Folders: ${sel.values.count { it.dir }} · Size: ${gb(walks.sumOf { it.size })} · Inaccessible: ${locked.size}"), fontSize = 12.sp)
                if (locked.isNotEmpty()) Text(locked.take(3).joinToString("\n"), fontSize = 10.sp)
                if (report.isNotEmpty()) Text(report, fontSize = 12.sp)
                Row {
                    TextButton({ sel.clear() }) { Text(t("پاک کردن", "Clear")) }
                    Button({ if (received) confirm = true else send() }, Modifier.weight(1f), enabled = !busy && walks.size == sel.size && walks.any { it.files.isNotEmpty() }) {
                        Text(if (received) t("وارد کردن انتخاب‌شده‌ها", "Import selected") else t("ارسال فایل‌های انتخاب‌شده", "Send selected files"))
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        text = { Text(t("فایل‌های هم‌نام در مقصد جایگزین می‌شوند. ادامه؟", "Existing files will be overwritten. Continue?")) },
        dismissButton = { TextButton({ confirm = false }) { Text(t("انصراف", "Cancel")) } },
        confirmButton = { TextButton({
            confirm = false; busy = true
            val files = sel.values.flatMap { it.walk?.files.orEmpty() }
            scope.launch {
                val (ok, bad) = withContext(Dispatchers.IO) { Browse.import(files, packs) }
                report = t("وارد شد: $ok · ناموفق: ${bad.size}\n", "Imported: $ok · Failed: ${bad.size}\n") + bad.take(5).joinToString("\n")
                busy = false
            }
        }) { Text(t("بله", "Yes")) } })
}
