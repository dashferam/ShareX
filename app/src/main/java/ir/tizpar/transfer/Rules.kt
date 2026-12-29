package ir.tizpar.transfer

/** Pure rules (no Android types): catalogue, privacy filter, path safety, categories, compatibility. */

enum class Kind { GAME, POJAV, TERMUX }

/** To support another application add one line here. */
class Supported(val id: String, val title: String, val kind: Kind, val packages: List<String>, val onlyExt: Set<String>? = null)

object Catalog {
    private val unreal = setOf("pak", "ucas", "utoc", "sig")
    val all = listOf(
        Supported("genshin", "Genshin Impact", Kind.GAME, listOf("com.miHoYo.GenshinImpact")),
        Supported("pubg", "PUBG Mobile", Kind.GAME,
            listOf("com.tencent.ig", "com.pubg.krmobile", "com.vng.pubgmobile", "com.rekoo.pubgm", "com.pubg.imobile"), unreal),
        Supported("codm", "Call of Duty Mobile", Kind.GAME, listOf("com.activision.callofduty.shooter", "com.garena.game.codm")),
        Supported("freefire", "Free Fire", Kind.GAME, listOf("com.dts.freefireth", "com.dts.freefiremax")),
        Supported("pojav", "PojavLauncher", Kind.POJAV, listOf("net.kdt.pojavlaunch", "net.kdt.pojavlaunch.debug")),
        Supported("termux", "Termux", Kind.TERMUX, listOf("com.termux")),
    )
    fun of(pkg: String) = all.find { pkg in it.packages }
}

/** Destination roots a package entry may point to. Nothing else is ever written. */
object Roots {
    const val OBB = "obb"                 // Android/obb/<pkg>
    const val DATA = "data"               // Android/data/<pkg>/files
    const val MC = "minecraft"            // PojavLauncher .minecraft
    const val TERMUX_HOME = "termuxhome"  // Termux $HOME, only through a folder the user granted
    const val TERMUX_KIT = "termuxkit"    // export made by the script inside Termux
    fun allowed(kind: Kind) = when (kind) {
        Kind.GAME -> setOf(OBB, DATA)
        Kind.POJAV -> setOf(MC)
        Kind.TERMUX -> setOf(TERMUX_HOME, TERMUX_KIT)
    }
}

/** Keeps account and authentication files out of packages. Based on names and types, not on file contents. */
object Privacy {
    private val dirs = setOf("accounts", "account", "shared_prefs", "databases", "cache", "caches", ".cache", "logs", "log",
        "crash-reports", "cookies", "mmkv", "savegames", "login", "msdk", ".ssh", ".gnupg", ".aws", ".kube", ".docker", ".password-store", "keyrings")
    private val files = setOf("launcher_profiles.json", "launcher_accounts.json", "accounts.json", "usercache.json", "session.lock",
        ".git-credentials", ".netrc", ".npmrc", ".pypirc", ".gitconfig", "hosts.yml", "rclone.conf",
        ".bash_history", ".zsh_history", ".python_history", ".node_repl_history", "fish_history", ".viminfo")
    private val words = Regex("account|token|credential|passw|secret|cookie|session|oauth|auth|login|apikey|api_key|keystore|id_rsa|id_ed25519")
    /** Binary resource containers: a name such as authlib.jar is a library, not a credential. */
    private val resourceExt = setOf("jar", "pak", "obb", "blk", "pck", "usm", "deb", "ucas", "utoc", "sig", "class", "so", "zip", "png", "ogg")
    private val privateExt = setOf("db", "sqlite", "sqlite3", "pem", "key", "p12", "jks", "log")
    private val gamePrivateExt = setOf("xml", "ini", "cfg", "conf", "sav", "plist", "txt")

    fun blocked(kind: Kind, root: String, path: String): Boolean {
        if (root == Roots.TERMUX_KIT) return false   // the export script applies its own exclusions
        val parts = path.lowercase().split('/')
        val name = parts.last(); val ext = name.substringAfterLast('.', "")
        val folders = parts.dropLast(1)
        // Minecraft asset/library trees use package-like folder names (com/mojang/authlib).
        val library = kind == Kind.POJAV && (parts.first() == "libraries" || parts.first() == "assets")
        if (!library && folders.any { it in dirs }) return true
        if (name in files || ext in privateExt) return true
        if (kind == Kind.GAME && (ext in gamePrivateExt || folders.any { it == "config" })) return true
        return ext !in resourceExt && !library && words.containsMatchIn(name)
    }
}

object Paths {
    /** True only for a plain relative path that cannot leave its root. */
    fun safe(p: String) = p.isNotEmpty() && !p.startsWith("/") && p.none { it == '\u0000' || it == '\n' || it == '\r' || it == '\\' } &&
        p.split('/').none { it.isEmpty() || it == "." || it == ".." }
    /** Single-quote for sh; names come from another device and must never be executed. */
    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}

object Categories {
    fun of(root: String, path: String): String = when (root) {
        Roots.OBB -> "obb"
        Roots.DATA -> "gamedata"
        Roots.TERMUX_HOME -> "home"
        Roots.TERMUX_KIT -> "tools"
        else -> when (path.substringBefore('/')) {
            "versions" -> "versions"
            "mods" -> "mods"
            "resourcepacks", "texturepacks" -> "resourcepacks"
            "shaderpacks" -> "shaders"
            "saves" -> "worlds"
            "assets", "libraries" -> "libraries"
            else -> "config"
        }
    }
    fun label(c: String, fa: Boolean) = when (c) {
        "obb" -> if (fa) "فایل‌های OBB" else "OBB files"
        "gamedata" -> if (fa) "منابع دانلودشده" else "Downloaded assets"
        "versions" -> if (fa) "نسخه‌های ماینکرفت" else "Minecraft versions"
        "mods" -> if (fa) "مادها" else "Mods"
        "resourcepacks" -> if (fa) "ریسورس‌پک" else "Resource packs"
        "shaders" -> if (fa) "شیدرها" else "Shaders"
        "worlds" -> if (fa) "دنیاها" else "Worlds"
        "libraries" -> if (fa) "کتابخانه‌ها و assets" else "Libraries and assets"
        "config" -> if (fa) "تنظیمات" else "Config"
        "home" -> if (fa) "پوشهٔ Home" else "Home folder"
        "tools" -> if (fa) "ابزارها و پکیج‌ها" else "Tools and packages"
        else -> c
    }
}

object Compat {
    private fun majorMinor(v: String) = Regex("\\d+(\\.\\d+)?").find(v)?.value ?: v
    /** Game assets are only valid for the same major.minor game version. */
    fun versionOk(kind: Kind, source: String, installed: String) =
        kind != Kind.GAME || source.isEmpty() || majorMinor(source) == majorMinor(installed)
}
