package ir.tizpar

import android.net.Uri
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.*

/** Stage 1 of SHAREit compatibility: read the receiver's QR and test what is reachable. No files are sent yet. */
object Probe { var qr by mutableStateOf<String?>(null) }

private fun open(ip: String, port: Int) = runCatching { Socket().use { it.connect(InetSocketAddress(ip, port), 800) } }.isSuccess

private fun report(text: String): String {
    val u = Uri.parse(text)
    val names = runCatching { u.queryParameterNames }.getOrDefault(emptySet<String>())
    val params = names.joinToString("\n") { k ->
        val v = u.getQueryParameter(k) ?: ""
        if (k == "ps") "$k = **** (${v.length})" else "$k = $v"
    }
    val hosts = listOfNotNull(u.getQueryParameter("ip"), u.getQueryParameter("lip"), "192.168.43.1", "192.168.49.1").distinct()
    val tests = hosts.joinToString("\n") { h -> "$h  2999:${if (open(h, 2999)) "OK" else "-"}  55283:${if (open(h, 55283)) "OK" else "-"}" }
    return "${u.host}${u.path ?: ""}\n$params\n\nIP: ${ips().joinToString()}\n$tests"
}

@Composable
fun ShareitReport() {
    val qr = Probe.qr ?: return
    val result by produceState(t("در حال بررسی…", "Checking…"), qr) {
        value = withContext(Dispatchers.IO) { runCatching { report(qr) }.getOrElse { "Error: ${it.message}" } }
    }
    AlertDialog(onDismissRequest = { Probe.qr = null }, confirmButton = { TextButton({ Probe.qr = null }) { Text(t("بستن", "Close")) } },
        title = { Text(t("تست سازگاری SHAREit (هنوز فایل نمی‌فرستد)", "SHAREit test (does not send files yet)")) },
        text = { Text(result, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) })
}
