package ir.tizpar.transfer

import java.io.File
import java.io.InputStream

/** A writable destination root. Implementations: plain files, Shizuku/root shell, a granted SAF folder. */
interface Dest {
    /** Size of an existing file, or null when it does not exist. */
    fun size(path: String): Long?
    fun sha(path: String): String?
    fun write(path: String, input: InputStream)
}

object Importer {
    /**
     * Verifies the whole package first, then copies and re-reads every file.
     * Throws [ResError]; returning means every file is present at the destination with the right checksum.
     */
    fun run(st: Stored, pack: Pack, dest: (String) -> Dest, free: () -> Long, progress: (stage: Int, done: Long, total: Long) -> Unit) {
        val total = pack.size
        var done = 0L
        for (e in pack.entries) {
            val f = st.file(e)
            if (!f.isFile || f.length() != e.size || e.sha.isEmpty() || sha256(f.inputStream()) != e.sha)
                throw ResError(Problem.CORRUPTED, e.path)
            done += e.size; progress(0, done, total)
        }
        val dests = pack.entries.map { it.root }.distinct().associateWith(dest)
        // Files already identical at the destination are skipped, which also resumes an interrupted import.
        val todo = pack.entries.filter { e -> dests.getValue(e.root).let { it.size(e.path) != e.size || it.sha(e.path) != e.sha } }
        val need = todo.sumOf { it.size }
        if (need > free() - (50L shl 20)) throw ResError(Problem.NO_SPACE, "$need")
        done = total - need
        for (e in todo) {
            val d = dests.getValue(e.root)
            try { st.file(e).inputStream().use { d.write(e.path, it) } }
            catch (x: ResError) { throw x }
            catch (x: Exception) { throw ResError(if (free() < e.size) Problem.NO_SPACE else Problem.COPY_FAILED, "${e.path}: ${x.message}") }
            if (d.size(e.path) != e.size || d.sha(e.path) != e.sha) throw ResError(Problem.COPY_FAILED, e.path)
            done += e.size; progress(1, done, total)
        }
    }
}

class FileDest(private val base: File) : Dest {
    private fun f(path: String) = File(base, path)
    override fun size(path: String) = f(path).takeIf { it.isFile }?.length()
    override fun sha(path: String) = f(path).takeIf { it.isFile }?.let { sha256(it.inputStream()) }
    override fun write(path: String, input: InputStream) {
        val target = f(path); target.parentFile?.mkdirs()
        val tmp = File(target.path + ".sharex-part")
        try {
            tmp.outputStream().use { input.copyTo(it, 1 shl 18) }
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true) }
        } finally { tmp.delete() }
    }
}
