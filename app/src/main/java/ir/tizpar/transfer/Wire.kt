package ir.tizpar.transfer

import java.io.*
import java.security.MessageDigest

/**
 * Resumable exchange of one package over an already authenticated connection:
 * manifest ->, <- status and the byte count already held per file, then per file the missing bytes and its SHA-256.
 */
object Wire {
    private const val CHUNK = 1 shl 18
    private const val MAX_MANIFEST = 32 shl 20
    private const val OK = 0
    private const val FULL = 1

    fun interface Opener { fun open(e: Entry): InputStream }

    fun send(o: DataOutputStream, i: DataInputStream, pack: Pack, source: Opener, progress: (Int) -> Unit, skipped: (Long) -> Unit) {
        val m = pack.json().toByteArray()
        require(m.size <= MAX_MANIFEST) { "too many files in one package" }
        o.writeInt(m.size); o.write(m); o.flush()
        if (i.readInt() != OK) throw ResError(Problem.NO_SPACE)
        val have = LongArray(pack.entries.size) { i.readLong() }
        val b = ByteArray(CHUNK)
        pack.entries.forEachIndexed { n, e ->
            val d = MessageDigest.getInstance("SHA-256")
            val from = have[n].coerceIn(0, e.size)
            source.open(e).use { input ->
                var at = 0L
                while (at < e.size) {
                    // Bytes the receiver already has are only hashed, never sent again.
                    val limit = if (at < from) from - at else e.size - at
                    val r = input.read(b, 0, minOf(limit, CHUNK.toLong()).toInt())
                    if (r < 0) throw IOException("file changed or unreadable: ${e.path}")
                    if (r == 0) continue
                    d.update(b, 0, r)
                    if (at >= from) { o.writeInt(r); o.write(b, 0, r); progress(r) }
                    at += r
                }
            }
            if (from > 0) skipped(from)
            o.writeInt(0); o.writeUTF(hex(d.digest())); o.flush()
        }
    }

    /** [free] is the space available where [root] lives. Returns the verified, stored package. */
    fun receive(i: DataInputStream, o: DataOutputStream, root: File, free: () -> Long,
                progress: (Int) -> Unit, skipped: (Long) -> Unit): Stored {
        val len = i.readInt(); require(len in 1..MAX_MANIFEST)
        val raw = ByteArray(len); i.readFully(raw)
        val pack = Pack.parse(String(raw))
        val st = Stored(File(root, pack.pkg))
        val previous = st.pack()?.fingerprint
        val wasAdded = st.state().status == Status.ADDED
        val have = pack.entries.map { e -> st.file(e).length().let { if (it > e.size) 0L else it } }
        val need = pack.size - have.sum()
        if (need > free() - (50L shl 20)) { o.writeInt(FULL); o.flush(); throw ResError(Problem.NO_SPACE, "$need") }
        st.writeManifest(pack); st.set(Status.RECEIVING)
        o.writeInt(OK); have.forEach { o.writeLong(it) }; o.flush()
        val b = ByteArray(CHUNK)
        val bad = mutableListOf<String>()
        pack.entries.forEachIndexed { n, e ->
            val f = st.file(e); f.parentFile?.mkdirs()
            val d = MessageDigest.getInstance("SHA-256")
            var at = have[n]
            if (at > 0) { f.inputStream().use { s -> while (true) { val r = s.read(b); if (r < 0) break; d.update(b, 0, r) } }; skipped(at) }
            FileOutputStream(f, at > 0).use { out ->
                while (true) {
                    val r = i.readInt(); if (r == 0) break
                    require(r in 1..CHUNK && at + r <= e.size) { "bad chunk" }
                    i.readFully(b, 0, r); out.write(b, 0, r); d.update(b, 0, r); at += r; progress(r)
                }
            }
            val expected = i.readUTF()
            if (at != e.size || hex(d.digest()) != expected) { f.delete(); bad += e.path } else e.sha = expected
        }
        if (bad.isNotEmpty()) {
            st.set(Status.FAILED, Problem.CORRUPTED, bad.first())
            throw ResError(Problem.CORRUPTED, bad.first())
        }
        prune(st, pack)
        st.writeManifest(pack)
        st.set(if (wasAdded && previous == pack.fingerprint) Status.ADDED else Status.RECEIVED)
        return st
    }

    /** Removes staged files left over from an older selection of the same application. */
    private fun prune(st: Stored, pack: Pack) {
        val keep = pack.entries.map { st.file(it).path }.toHashSet()
        File(st.dir, "files").walkBottomUp().forEach { if (it.isFile && it.path !in keep) it.delete() else if (it.isDirectory) it.delete() }
    }
}
