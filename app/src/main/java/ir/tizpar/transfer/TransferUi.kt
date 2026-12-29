package ir.tizpar.transfer

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import ir.tizpar.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Folder icon with the application's own icon next to it, so the owner is obvious. */
@Composable
private fun FolderIcon(app: @Composable (Modifier) -> Unit) = Box(Modifier.size(58.dp)) {
    Icon(Icons.Rounded.Folder, null, Modifier.size(50.dp), U.blue)
    app(Modifier.align(Alignment.BottomEnd).size(30.dp))
}

@Composable
private fun CommandBox(command: String) {
    val clip = LocalClipboardManager.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(command, Modifier.weight(1f), fontSize = 12.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        }
        IconButton({ clip.setText(AnnotatedString(command)) }) { Icon(Icons.Rounded.ContentCopy, t("کپی", "Copy")) }
    }
}

@Composable
private fun folderPicker(pkg: String, done: () -> Unit): () -> Unit {
    val ctx = LocalContext.current.applicationContext
    val launcher = rememberLauncherForActivityResult(OpenDocumentTree()) { u: Uri? ->
        if (u != null) runCatching { Grants.save(ctx, pkg, u) }.onSuccess { done() }
            .onFailure { S.msg = t("اجازهٔ این پوشه ذخیره نشد", "Could not keep access to this folder") }
    }
    return { launcher.launch(null) }
}

@Composable
fun MainActivity.ResourceCard(card: CardInfo) {
    val job = Library.jobs[card.pkg]
    val state = card.state
    val added = state.status == Status.ADDED
    val incomplete = state.status == Status.RECEIVING
    var confirm by remember { mutableStateOf(false) }
    val pick = folderPicker(card.pkg) { Library.add(applicationContext, card) }
    val strike = if (added) TextDecoration.LineThrough else null
    Column(Modifier.fillMaxWidth().glass(18).padding(12.dp), Arrangement.spacedBy(8.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Row(Modifier.fillMaxWidth().alpha(if (added) .35f else 1f), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                FolderIcon { m -> card.icon?.let { Image(it, null, m) } ?: AppIcon(card.pkg, m) }
                Column(Modifier.weight(1f)) {
                    Text(card.name, fontWeight = FontWeight.Bold, maxLines = 1, textDecoration = strike)
                    Text(gb(card.size) + (if (card.version.isNotEmpty()) "  •  v${card.version}" else ""), fontSize = 12.sp, textDecoration = strike)
                    Text(card.categories.joinToString("، ") { Categories.label(it, S.fa) }, fontSize = 12.sp, textDecoration = strike)
                }
                Button({ Library.add(applicationContext, card) },
                    enabled = job == null && !added && !incomplete && state.status != Status.WAITING_TERMUX) {
                    Text(t("اضافه کردن", "Add"))
                }
            }
            if (added) Text(t("اضافه شده", "Added"), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = U.blue, textAlign = TextAlign.Center)
        }
        if (job != null) {
            val p = (job.done.toFloat() / job.total.coerceAtLeast(1)).coerceIn(0f, 1f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("  " + (if (job.stage == 0) t("در حال بررسی سلامت بسته", "Checking the package") else t("در حال کپی و راستی‌آزمایی", "Copying and verifying")) +
                    "  ${(p * 100).toInt()}%", fontSize = 13.sp)
            }
            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
        } else when {
            incomplete -> Text(if (S.busy) t("در حال دریافت…", "Receiving…")
                else t("انتقال ناقص است. فرستنده همین منابع را دوباره بفرستد تا از همان‌جا ادامه پیدا کند.",
                    "Transfer is incomplete. Have the sender send the same resources again; it resumes."), fontSize = 13.sp)
            state.status == Status.FAILED && state.problem != null -> {
                val e = explain(state.problem, state.detail)
                Text(e.title, fontWeight = FontWeight.Bold, color = Color(0xFFEF5350))
                Text(e.why, fontSize = 13.sp)
                Text(e.next, fontSize = 13.sp)
                if (state.problem == Problem.NO_PERMISSION) TextButton({ askAccess() }) { Text(t("دادن دسترسی", "Grant access")) }
                val kind = Catalog.of(card.pkg)?.kind
                if (state.problem == Problem.INACCESSIBLE && kind != Kind.GAME) TextButton({ pick() }) { Text(t("انتخاب پوشه", "Choose folder")) }
            }
            state.status == Status.WAITING_TERMUX -> {
                Text(t("فایل‌ها آماده‌اند ولی هنوز اضافه نشده‌اند. این دستور را داخل Termux اجرا کنید و برگردید:",
                    "Files are staged but not added yet. Run this inside Termux, then come back:"), fontSize = 13.sp)
                CommandBox(RESTORE_COMMAND)
                TextButton({ Library.refresh() }) { Text(t("بررسی دوباره", "Check again")) }
            }
        }
        if (job == null) Row(Modifier.fillMaxWidth(), Arrangement.End) {
            if (added && java.io.File(card.stored.dir, "files").exists())
                TextButton({ Library.freeStaged(card) }) { Text(t("آزاد کردن فضای نسخهٔ موقت", "Free the staged copy")) }
            TextButton({ confirm = true }) { Text(t("حذف بسته", "Remove package")) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(t("حذف بسته؟", "Remove package?")) },
        text = { Text(t("نسخهٔ دریافتی ${card.name} از ShareX پاک می‌شود. فایل‌های داخل خود برنامه دست‌نخورده می‌مانند.",
            "The received copy of ${card.name} is deleted from ShareX. Files inside the app itself stay.")) },
        confirmButton = { TextButton({ confirm = false; Library.delete(card) }) { Text(t("حذف", "Delete")) } },
        dismissButton = { TextButton({ confirm = false }) { Text(t("انصراف", "Cancel")) } })
}

/** Send page tab: what was found, what cannot be transferred, and why. */
@Composable
fun ResourcePicker() {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun scan() {
        if (scanning) return
        scanning = true; error = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { ResourceScanner.scan(ctx, S.fa) } }
            r.onSuccess { Outgoing.scans = it; Outgoing.selected.clear() }.onFailure { error = it.message ?: "scan failed" }
            scanning = false
        }
    }
    LaunchedEffect(Unit) { if (Outgoing.scans == null) scan() }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("انتقال دادهٔ بازی و برنامه", "Game & App Data Transfer"), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                if (scanning) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else IconButton({ scan() }) { Icon(Icons.Rounded.Refresh, t("اسکن دوباره", "Scan again")) }
            }
            Text(t("حساب‌ها، رمزها و نشست‌های ورود فرستاده نمی‌شوند.", "Accounts, passwords and login sessions are not sent."), fontSize = 12.sp)
            if (error.isNotEmpty()) Text(t("اسکن ناموفق: $error", "Scan failed: $error"), color = Color(0xFFEF5350))
            if (Outgoing.scans?.isEmpty() == true) Text(t("هیچ‌کدام از برنامه‌های پشتیبانی‌شده نصب نیست.", "No supported app is installed."))
        }
        items(Outgoing.scans.orEmpty(), key = { it.pkg }) { s -> ScanCard(s) { scan() } }
    }
}

@Composable
private fun ScanCard(s: Scan, rescan: () -> Unit) {
    val pick = folderPicker(s.pkg, rescan)
    var command by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val chosen = Outgoing.selected[s.pkg]?.second.orEmpty()
    val groups = remember(s) { s.entries.groupBy { Categories.of(it.root, it.path) }.mapValues { g -> g.value.sumOf { it.size } } }
    Column(Modifier.fillMaxWidth().glass(18).padding(12.dp), Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FolderIcon { AppIcon(s.pkg, it) }
            Column(Modifier.weight(1f)) {
                Text(s.label, fontWeight = FontWeight.Bold)
                Text("v${s.info.versionName}  •  " + gb(groups.values.sum()), fontSize = 12.sp)
            }
        }
        groups.forEach { (c, size) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(c in chosen, { on ->
                    val next = if (on) chosen + c else chosen - c
                    if (next.isEmpty()) Outgoing.selected.remove(s.pkg) else Outgoing.selected.put(s.pkg, s to next)
                })
                Text(Categories.label(c, S.fa), Modifier.weight(1f))
                Text(gb(size), fontSize = 12.sp)
            }
        }
        if (groups.isEmpty()) Text(t("چیز قابل انتقالی پیدا نشد", "Nothing transferable was found"), fontSize = 13.sp)
        s.notes.forEach { Text(it, fontSize = 12.sp) }
        s.restricted.forEach {
            Row {
                Icon(Icons.Rounded.Lock, null, Modifier.size(16.dp))
                Column(Modifier.padding(start = 6.dp)) {
                    Text(it.what, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(it.why, fontSize = 12.sp)
                }
            }
        }
        if (s.privateSkipped > 0) Text(t("${s.privateSkipped} فایل خصوصی یا غیرمنبع کنار گذاشته شد", "${s.privateSkipped} private or non-resource files left out"), fontSize = 12.sp)
        if (s.app.kind != Kind.GAME) TextButton({ pick() }) { Text(t("انتخاب پوشه", "Choose folder")) }
        if (s.app.kind == Kind.TERMUX) {
            TextButton({ runCatching { writeExportScript() }.onSuccess { command = it; error = "" }.onFailure { error = it.message ?: "" } }) {
                Text(t("دستور خروجی گرفتن از پکیج‌ها", "Command to export packages"))
            }
            if (command.isNotEmpty()) {
                CommandBox(command)
                Text(t("بعد از پایان، دکمهٔ اسکن دوباره را بزنید.", "When it finishes, tap scan again."), fontSize = 12.sp)
            }
            if (error.isNotEmpty()) Text(t("اسکریپت ساخته نشد؛ دسترسی حافظه را بررسی کنید: $error", "Could not write the script; check storage access: $error"), fontSize = 12.sp)
        }
    }
}
