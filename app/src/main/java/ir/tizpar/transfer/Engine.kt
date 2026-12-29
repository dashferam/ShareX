package ir.tizpar.transfer

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.util.Base64
import androidx.core.graphics.drawable.toBitmap
import ir.tizpar.SD
import ir.tizpar.base
import ir.tizpar.run as exec
import java.io.ByteArrayOutputStream
import java.io.File

val resourcesDir get() = File("$base/Resources")
val termuxExportDir get() = File("$base/TermuxExport")
val termuxToolsDir get() = File("$base/TermuxTools")
fun termuxRestoreDir() = File("$base/TermuxRestore")
fun freeSpace(): Long = StatFs(SD).availableBytes

fun storageGranted(ctx: Context) = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

/** The export script is copied where Termux can reach it. Returns the command to type in Termux. */
fun writeExportScript(): String {
    termuxToolsDir.mkdirs()
    File(termuxToolsDir, "export.sh").writeText(TermuxScripts.EXPORT)
    return "termux-setup-storage; bash /sdcard/ShareX/TermuxTools/export.sh"
}
const val RESTORE_COMMAND = "termux-setup-storage; bash /sdcard/ShareX/TermuxRestore/restore.sh"

class Installed(val versionName: String, val versionCode: Long)
@Suppress("DEPRECATION")
fun installed(ctx: Context, pkg: String): Installed? = try {
    val p = ctx.packageManager.getPackageInfo(pkg, 0)
    Installed(p.versionName ?: "", if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong())
} catch (e: PackageManager.NameNotFoundException) { null }

class FoundRoot(val root: String, val source: Source, val entries: List<Entry>, val via: String)
class Restricted(val what: String, val why: String)
/** What one installed application can and cannot give. */
class Scan(val app: Supported, val pkg: String, val info: Installed, val label: String,
           val roots: List<FoundRoot>, val restricted: List<Restricted>, val privateSkipped: Int, val notes: List<String>) {
    val entries get() = roots.flatMap { it.entries }
}

object ResourceScanner {
    fun scan(ctx: Context, fa: Boolean): List<Scan> = Catalog.all.flatMap { app ->
        app.packages.mapNotNull { pkg -> installed(ctx, pkg)?.let { one(ctx, app, pkg, it, fa) } }
    }

    private fun one(ctx: Context, app: Supported, pkg: String, info: Installed, fa: Boolean): Scan {
        fun s(f: String, e: String) = if (fa) f else e
        val roots = mutableListOf<FoundRoot>()
        val restricted = mutableListOf<Restricted>()
        val notes = mutableListOf<String>()
        var skipped = 0
        val grant = Grants.get(ctx, pkg)

        fun add(root: String, source: Source, via: String): Boolean {
            val list = source.list() ?: return false
            val ok = list.filter { (path, _) ->
                Paths.safe(path) && !path.endsWith(".sharex-part") &&
                    (app.onlyExt == null || root != Roots.DATA || path.substringAfterLast('.', "").lowercase() in app.onlyExt) &&
                    !Privacy.blocked(app.kind, root, path)
            }
            skipped += list.size - ok.size
            if (ok.isNotEmpty()) roots += FoundRoot(root, source, ok.map { Entry(root, it.first, it.second) }, via)
            return true
        }
        /** Tries normal file access first, then Shizuku/root. A folder that cannot be opened is reported, never guessed. */
        fun storage(root: String, path: String, title: String) {
            if (add(root, FileSource(File(path)), s("دسترسی فایل", "file access"))) return
            if (privileged()) {
                if (add(root, ShellSource(path), "Shizuku/root")) return
                notes += s("$title: پوشه‌ای پیدا نشد (شاید هنوز چیزی دانلود نشده)", "$title: no folder found (nothing downloaded yet?)")
            } else if (Build.VERSION.SDK_INT >= 30 || File(path).exists()) restricted += Restricted(title,
                s("اندروید اجازهٔ دیدن این پوشه را نمی‌دهد و محتوایش بررسی نشده است. Shizuku را فعال کنید.",
                    "Android blocks this folder, so it was not scanned. Enable Shizuku."))
            else notes += s("$title: وجود ندارد", "$title: not present")
        }

        when (app.kind) {
            Kind.GAME -> {
                storage(Roots.OBB, "$SD/Android/obb/$pkg", "Android/obb")
                storage(Roots.DATA, "$SD/Android/data/$pkg/files", "Android/data")
                restricted += Restricted(s("حافظهٔ داخلی بازی", "Game private storage"),
                    s("حساب، ورود و تنظیمات بازی منتقل نمی‌شود.", "Account, login and settings are never transferred."))
            }
            Kind.POJAV -> {
                var found = false
                if (grant != null) found = add(Roots.MC, grant.Folder(if (grant.hasDir(".minecraft")) ".minecraft" else ""), s("پوشهٔ انتخابی", "chosen folder"))
                if (!found) for (dir in listOf("$SD/games/PojavLauncher/.minecraft", "$SD/Android/data/$pkg/files/.minecraft")) {
                    if (add(Roots.MC, FileSource(File(dir)), s("دسترسی فایل", "file access"))) { found = true; break }
                    if (privileged() && add(Roots.MC, ShellSource(dir), "Shizuku/root")) { found = true; break }
                }
                if (!found) restricted += Restricted(".minecraft",
                    s("دکمهٔ «انتخاب پوشه» را بزنید و در منوی کناری PojavLauncher و سپس پوشهٔ .minecraft را انتخاب کنید.",
                        "Tap “Choose folder”, open PojavLauncher in the side menu and select .minecraft."))
                restricted += Restricted(s("حساب‌های ماینکرفت", "Minecraft accounts"), s("عمداً کنار گذاشته می‌شوند.", "Deliberately excluded."))
                val versions = roots.flatMap { it.entries }.filter { it.path.startsWith("versions/") && it.path.endsWith(".json") }
                    .map { it.path.split('/')[1] }.distinct()
                if (versions.isNotEmpty()) notes += s("نسخه‌ها: ", "Versions: ") + versions.joinToString()
            }
            Kind.TERMUX -> {
                val done = File(termuxExportDir, "complete").exists()
                if (done) {
                    add(Roots.TERMUX_KIT, FileSource(termuxExportDir), s("خروجی اسکریپت", "export script"))
                    val names = File(termuxExportDir, "versions.txt").takeIf { it.exists() }?.readLines().orEmpty()
                    val main = names.filter { it.startsWith("openjdk-") || it.substringBefore(' ') in setOf("python", "git", "nodejs", "clang", "golang", "rust") }
                    notes += s("${names.size} پکیج در خروجی", "${names.size} packages in the export") + if (main.isEmpty()) "" else ": " + main.joinToString("، ")
                } else restricted += Restricted(s("پکیج‌ها و ابزارهای نصب‌شده", "Installed packages and tools"),
                    s("در حافظهٔ خصوصی Termux هستند و بررسی نشده‌اند. اول دستور خروجی را داخل Termux اجرا کنید.",
                        "They are in Termux private storage and were not scanned. Run the export command inside Termux first."))
                if (grant != null) { if (!add(Roots.TERMUX_HOME, grant.Folder(""), s("پوشهٔ انتخابی", "chosen folder")))
                    restricted += Restricted("Home", s("پوشهٔ انتخابی خوانده نشد؛ دوباره انتخابش کنید.", "Chosen folder unreadable; pick it again.")) }
            }
        }
        val label = ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
        return Scan(app, pkg, info, label, roots, restricted, skipped, notes)
    }

    private fun icon(ctx: Context, pkg: String) = runCatching {
        val o = ByteArrayOutputStream()
        ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).compress(Bitmap.CompressFormat.PNG, 100, o)
        Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }.getOrDefault("")

    /** Builds the manifest and the reader for the categories the user selected. */
    fun pack(ctx: Context, scan: Scan, categories: Set<String>, sender: String): Pair<Pack, Wire.Opener> {
        val sources = HashMap<String, Source>()
        val entries = mutableListOf<Entry>()
        for (r in scan.roots) {
            val chosen = r.entries.filter { Categories.of(it.root, it.path) in categories }
            if (chosen.isNotEmpty()) { sources[r.root] = r.source; entries += chosen }
        }
        val pack = Pack(scan.pkg, scan.label, scan.info.versionName, scan.info.versionCode,
            Build.SUPPORTED_ABIS.firstOrNull() ?: "", sender, System.currentTimeMillis(), icon(ctx, scan.pkg), entries)
        return pack to Wire.Opener { sources.getValue(it.root).open(it.path) }
    }
}

/** Imports one received package into the installed application. */
object ResourceImport {
    private fun writable(dir: File) = runCatching {
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val probe = File(dir, ".sharex-probe"); probe.writeText("x"); probe.delete()
    }.getOrDefault(false)

    /** Returns the resulting status; every failure is a [ResError]. */
    fun add(ctx: Context, st: Stored, progress: (Int, Long, Long) -> Unit): Status {
        val pack = st.pack() ?: throw ResError(Problem.CORRUPTED, "manifest.json")
        val app = Catalog.of(pack.pkg) ?: throw ResError(Problem.INCOMPATIBLE, pack.pkg)
        if (!storageGranted(ctx)) throw ResError(Problem.NO_PERMISSION)
        val info = installed(ctx, pack.pkg) ?: run {
            val other = app.packages.firstOrNull { installed(ctx, it) != null }
            throw if (other != null) ResError(Problem.INCOMPATIBLE, "${pack.pkg} ≠ $other") else ResError(Problem.NOT_INSTALLED, pack.appName)
        }
        if (!Compat.versionOk(app.kind, pack.versionName, info.versionName))
            throw ResError(Problem.UNSUPPORTED_VERSION, "${pack.versionName} → ${info.versionName}")
        if (app.kind == Kind.GAME && privileged()) exec("am force-stop ${pack.pkg}")

        val kit = pack.entries.any { it.root == Roots.TERMUX_KIT }
        Importer.run(st, pack, { root -> destination(ctx, pack.pkg, root) }, ::freeSpace, progress)
        if (!kit) return Status.ADDED
        writeRestoreKit(pack)
        return Status.WAITING_TERMUX
    }

    private fun destination(ctx: Context, pkg: String, root: String): Dest {
        fun storage(path: String): Dest = when {
            writable(File(path)) -> FileDest(File(path))
            privileged() && exec("mkdir -p ${Paths.quote(path)} && test -w ${Paths.quote(path)}") -> ShellDest(path)
            else -> throw ResError(Problem.INACCESSIBLE, path)
        }
        val grant = Grants.get(ctx, pkg)
        return when (root) {
            Roots.OBB -> storage("$SD/Android/obb/$pkg")
            Roots.DATA -> storage("$SD/Android/data/$pkg/files")
            Roots.MC -> if (grant != null) grant.Folder(if (grant.hasDir(".minecraft")) ".minecraft" else "") else {
                val legacy = File("$SD/games/PojavLauncher/.minecraft")
                if (legacy.isDirectory) storage(legacy.path) else storage("$SD/Android/data/$pkg/files/.minecraft")
            }
            Roots.TERMUX_HOME -> grant?.Folder("") ?: throw ResError(Problem.INACCESSIBLE, "Termux Home")
            Roots.TERMUX_KIT -> FileDest(termuxRestoreDir().also { it.deleteRecursively(); it.mkdirs() })
            else -> throw ResError(Problem.INCOMPATIBLE, root)
        }
    }

    private fun writeRestoreKit(pack: Pack) {
        val dir = termuxRestoreDir()
        File(dir, "SHA256SUMS").writeText(pack.entries.filter { it.root == Roots.TERMUX_KIT }.joinToString("") { "${it.sha}  ${it.path}\n" })
        File(dir, "restore.sh").writeText(TermuxScripts.restore(pack.fingerprint))
    }

    /** Null while the user has not run the script yet. */
    fun termuxResult(pack: Pack): String? = File(termuxRestoreDir(), "result.txt").takeIf { it.exists() }?.readText()?.trim()
        ?.takeIf { it.startsWith("FAIL") || it == "OK ${pack.fingerprint}" }
}
