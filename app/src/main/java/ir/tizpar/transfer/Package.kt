package ir.tizpar.transfer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

class Entry(val root: String, val path: String, val size: Long, var sha: String = "")

/** The ShareX resource package: this manifest plus files/<root>/<path>. */
class Pack(
    val pkg: String, val appName: String, val versionName: String, val versionCode: Long,
    val abi: String, val sender: String, val created: Long, val icon: String, val entries: List<Entry>,
) {
    val size get() = entries.sumOf { it.size }
    val categories get() = entries.map { Categories.of(it.root, it.path) }.distinct()
    /** Changes whenever any file differs, so an old "added" mark is not reused for new content. */
    val fingerprint get() = sha256(entries.joinToString("\n") { "${it.root}/${it.path}:${it.size}:${it.sha}" }.byteInputStream())

    fun json(): String = JSONObject().put("format", FORMAT).put("package", pkg).put("appName", appName)
        .put("versionName", versionName).put("versionCode", versionCode).put("abi", abi).put("sender", sender)
        .put("created", created).put("icon", icon).put("categories", JSONArray(categories)).put("totalSize", size)
        .put("files", JSONArray().also { a -> entries.forEach {
            a.put(JSONObject().put("root", it.root).put("path", it.path).put("size", it.size).put("sha256", it.sha))
        } }).toString()

    companion object {
        const val FORMAT = 1
        /** Throws IllegalArgumentException for anything that is not a well formed, safe manifest. */
        fun parse(text: String): Pack {
            val j = JSONObject(text)
            require(j.getInt("format") == FORMAT) { "unknown package format" }
            val pkg = j.getString("package")
            val app = requireNotNull(Catalog.of(pkg)) { "unsupported application $pkg" }
            val a = j.getJSONArray("files")
            val seen = HashSet<String>()
            val entries = (0 until a.length()).map { n ->
                val f = a.getJSONObject(n)
                val e = Entry(f.getString("root"), f.getString("path"), f.getLong("size"), f.optString("sha256"))
                require(e.root in Roots.allowed(app.kind) && Paths.safe(e.path) && e.size >= 0) { "unsafe entry ${e.path}" }
                require(!Privacy.blocked(app.kind, e.root, e.path)) { "private file in package: ${e.path}" }
                require(seen.add("${e.root}/${e.path}")) { "duplicate entry ${e.path}" }
                e
            }
            require(entries.isNotEmpty()) { "empty package" }
            return Pack(pkg, j.getString("appName"), j.optString("versionName"), j.optLong("versionCode"),
                j.optString("abi"), j.optString("sender"), j.optLong("created"), j.optString("icon"), entries)
        }
    }
}

fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
fun sha256(i: InputStream): String {
    val d = MessageDigest.getInstance("SHA-256")
    val b = ByteArray(1 shl 18)
    i.use { while (true) { val n = it.read(b); if (n < 0) break; d.update(b, 0, n) } }
    return hex(d.digest())
}

enum class Status { RECEIVING, RECEIVED, IMPORTING, WAITING_TERMUX, ADDED, FAILED }

enum class Problem {
    NOT_INSTALLED, UNSUPPORTED_VERSION, INCOMPATIBLE, NO_PERMISSION, INACCESSIBLE, NO_SPACE, CORRUPTED, INTERRUPTED, COPY_FAILED
}

class ResError(val problem: Problem, val detail: String = "") : Exception("$problem $detail")

class State(val status: Status, val problem: Problem? = null, val detail: String = "")

/** One received package on disk. All state survives restarting the app. */
class Stored(val dir: File) {
    val manifestFile = File(dir, "manifest.json")
    private val stateFile = File(dir, "state.json")
    fun file(e: Entry) = File(dir, "files/${e.root}/${e.path}")
    fun pack(): Pack? = runCatching { Pack.parse(manifestFile.readText()) }.getOrNull()
    fun state(): State = runCatching {
        val j = JSONObject(stateFile.readText())
        State(Status.valueOf(j.getString("status")), j.optString("problem").takeIf { it.isNotEmpty() }?.let { Problem.valueOf(it) }, j.optString("detail"))
    }.getOrDefault(State(Status.RECEIVING))
    fun set(status: Status, problem: Problem? = null, detail: String = "") {
        dir.mkdirs()
        writeAtomic(stateFile, JSONObject().put("status", status.name).put("problem", problem?.name ?: "")
            .put("detail", detail).put("time", System.currentTimeMillis()).toString())
    }
    fun writeManifest(p: Pack) { dir.mkdirs(); writeAtomic(manifestFile, p.json()) }
    private fun writeAtomic(f: File, text: String) {
        val tmp = File(f.path + ".tmp"); tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }
}
