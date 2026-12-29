package ir.tizpar.transfer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import ir.tizpar.root
import ir.tizpar.shell
import ir.tizpar.shizuku
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream

/** A readable resource root. [list] returns null when Android does not let us look inside. */
interface Source {
    fun list(): List<Pair<String, Long>>?
    fun open(path: String): InputStream
}

class FileSource(private val base: File) : Source {
    override fun list(): List<Pair<String, Long>>? {
        if (base.listFiles() == null) return null
        return base.walkTopDown()
            .onEnter { it == base || it.canonicalFile == File(it.parentFile!!.canonicalFile, it.name) } // no symlink loops
            .filter { it.isFile }.map { it.toRelativeString(base) to it.length() }.toList()
    }
    override fun open(path: String): InputStream = File(base, path).inputStream()
}

private fun sh(cmd: String): Pair<Int, String> {
    val p = shell("$cmd 2>/dev/null")
    val out = p.inputStream.bufferedReader().readText()
    return p.waitFor() to out
}
fun privileged() = root || shizuku()

/** Shizuku or root access, for Android/data which normal apps cannot open. */
class ShellSource(private val base: String) : Source {
    override fun list(): List<Pair<String, Long>>? {
        val (code, out) = sh("cd ${Paths.quote(base)} && find . -type f -exec stat -c '%s|%n' {} +")
        if (code != 0) return null
        return out.lineSequence().mapNotNull { line ->
            val size = line.substringBefore('|').toLongOrNull() ?: return@mapNotNull null
            line.substringAfter('|').removePrefix("./") to size
        }.toList()
    }
    override fun open(path: String): InputStream {
        val p = shell("cat ${Paths.quote("$base/$path")} 2>/dev/null")
        return object : FilterInputStream(p.inputStream) {
            override fun close() { super.close(); p.destroy() }
        }
    }
}

class ShellDest(private val base: String) : Dest {
    private fun q(path: String) = Paths.quote("$base/$path")
    override fun size(path: String) = sh("stat -c %s ${q(path)}").takeIf { it.first == 0 }?.second?.trim()?.toLongOrNull()
    override fun sha(path: String) = sh("sha256sum ${q(path)}").takeIf { it.first == 0 }?.second?.substringBefore(' ')
    override fun write(path: String, input: InputStream) {
        val target = "$base/$path"
        val tmp = Paths.quote("$target.sharex-part")
        val p = shell("mkdir -p ${Paths.quote(target.substringBeforeLast('/'))} && cat > $tmp && mv -f $tmp ${Paths.quote(target)}")
        p.outputStream.use { input.copyTo(it, 1 shl 18) }
        check(p.waitFor() == 0) { "shell write failed" }
    }
}

/** A folder the user picked in the system file picker (PojavLauncher and Termux both publish theirs). */
class Tree(private val ctx: Context, val uri: Uri) {
    private class Node(val id: String, val dir: Boolean, val size: Long)
    private val cache = HashMap<String, MutableMap<String, Node>>()
    private val top = DocumentsContract.getTreeDocumentId(uri)
    private fun doc(id: String) = DocumentsContract.buildDocumentUriUsingTree(uri, id)

    private fun children(id: String): MutableMap<String, Node> = cache.getOrPut(id) {
        val out = LinkedHashMap<String, Node>()
        val q = DocumentsContract.buildChildDocumentsUriUsingTree(uri, id)
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        requireNotNull(ctx.contentResolver.query(q, cols, null, null, null)) { "folder not readable" }.use { c ->
            while (c.moveToNext()) out[c.getString(1)] = Node(c.getString(0), c.getString(2) == Document.MIME_TYPE_DIR, c.getLong(3))
        }
        out
    }
    private fun find(path: String): Node? {
        var n = Node(top, true, 0)
        for (part in path.split('/')) n = (if (n.dir) children(n.id)[part] else null) ?: return null
        return n
    }
    fun hasDir(name: String) = runCatching { children(top)[name]?.dir == true }.getOrDefault(false)

    /** [sub] is a folder inside the granted one, or empty. */
    inner class Folder(private val sub: String) : Source, Dest {
        private fun full(path: String) = if (sub.isEmpty()) path else "$sub/$path"
        override fun list(): List<Pair<String, Long>>? = runCatching {
            val start = if (sub.isEmpty()) top else find(sub)!!.id
            val out = mutableListOf<Pair<String, Long>>()
            fun walk(id: String, prefix: String, depth: Int) {
                if (depth > 40) return
                children(id).forEach { (name, n) -> if (n.dir) walk(n.id, "$prefix$name/", depth + 1) else out += "$prefix$name" to n.size }
            }
            walk(start, "", 0)
            out
        }.getOrNull()
        override fun open(path: String): InputStream = ctx.contentResolver.openInputStream(doc(find(full(path))!!.id))!!
        override fun size(path: String) = find(full(path))?.takeIf { !it.dir }?.size
        override fun sha(path: String) = find(full(path))?.takeIf { !it.dir }?.let { sha256(ctx.contentResolver.openInputStream(doc(it.id))!!) }
        override fun write(path: String, input: InputStream) {
            val parts = full(path).split('/')
            var parent = top
            for (part in parts.dropLast(1)) parent = (children(parent)[part] ?: create(parent, part, Document.MIME_TYPE_DIR)).id
            val node = children(parent)[parts.last()] ?: create(parent, parts.last(), "application/octet-stream")
            val written = ctx.contentResolver.openOutputStream(doc(node.id), "wt")!!.use { input.copyTo(it, 1 shl 18) }
            children(parent)[parts.last()] = Node(node.id, false, written) // content is re-read and hashed afterwards
        }
        private fun create(parent: String, name: String, mime: String): Node {
            val made = checkNotNull(DocumentsContract.createDocument(ctx.contentResolver, doc(parent), mime, name)) { "cannot create $name" }
            val n = Node(DocumentsContract.getDocumentId(made), mime == Document.MIME_TYPE_DIR, 0)
            children(parent)[name] = n
            return n
        }
    }
}

/** Folder grants the user gave, kept across restarts. */
object Grants {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("grants", 0)
    fun save(ctx: Context, pkg: String, uri: Uri) {
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        prefs(ctx).edit().putString(pkg, uri.toString()).apply()
    }
    fun get(ctx: Context, pkg: String): Tree? {
        val s = prefs(ctx).getString(pkg, null) ?: return null
        val uri = Uri.parse(s)
        if (ctx.contentResolver.persistedUriPermissions.none { it.uri == uri && it.isWritePermission }) return null
        return Tree(ctx, uri)
    }
}
