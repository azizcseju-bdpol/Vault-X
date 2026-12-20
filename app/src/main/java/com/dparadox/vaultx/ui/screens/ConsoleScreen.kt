@file:OptIn(ExperimentalMaterial3Api::class)

package com.dparadox.vaultx.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.share.ShareManager
import kotlinx.coroutines.delay
import com.dparadox.vaultx.ui.MainViewModel
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

/**
 * Built-in mini terminal: runs `sh -c <command>` inside the app sandbox (no root, no Termux).
 * $CF is replaced by the cloudflared binary path. Preset buttons run common commands in one tap.
 */
@Composable
fun ConsoleScreen(nav: NavController, main: MainViewModel) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as VaultXApp).sl }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val lines = remember { mutableStateListOf<String>() }
    var cmd by remember { mutableStateOf("\$CF --version") }
    var port by remember { mutableStateOf("") }
    var proc by remember { mutableStateOf<Process?>(null) }
    var url by remember { mutableStateOf<String?>(null) }
    val cf by produceState<File?>(null) { value = sl.share.tunnelBinary(sl.settings.cfPath.first()) }
    val list = rememberLazyListState()
    val urlRegex = remember { Regex("https://(?!api\\.)[a-z0-9-]+\\.trycloudflare\\.com") }

    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }
    DisposableEffect(Unit) { onDispose { proc?.destroy() } }

    fun run(command: String) {
        proc?.destroy(); url = null
        cmd = command
        lines.add("$ $command")
        val cfPath = cf?.path ?: "/nonexistent/cloudflared"
        scope.launch(Dispatchers.IO) {
            try {
                val pb = ProcessBuilder("sh", "-c", command).redirectErrorStream(true)
                pb.environment()["CF"] = cfPath
                pb.environment()["HOME"] = ctx.filesDir.path
                pb.environment()["TMPDIR"] = ctx.cacheDir.path
                val p = pb.start()
                scope.launch(Dispatchers.Main) { proc = p }
                p.inputStream.bufferedReader().forEachLine { l ->
                    // Snapshot state must only be touched on the main thread.
                    scope.launch(Dispatchers.Main) {
                        urlRegex.find(l)?.let { url = it.value }
                        lines.add(l)
                        if (lines.size > 2000 && lines.isNotEmpty()) lines.removeAt(0)
                    }
                }
                val exit = p.waitFor()
                scope.launch(Dispatchers.Main) { lines.add("[exit $exit]"); proc = null }
            } catch (e: Exception) {
                scope.launch(Dispatchers.Main) { lines.add("[error] ${e.message}"); proc = null }
            }
        }
    }

    val p = port.ifBlank { "8080" }
    fun warnIfClosed(portNum: Int) {
        scope.launch(Dispatchers.IO) {
            val open = try { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", portNum), 500); true } } catch (e: Exception) { false }
            if (!open) scope.launch(Dispatchers.Main) { lines.add("[warn] nothing listens on 127.0.0.1:$portNum, so the public URL will show 502. Create a link in the Share tab and use its port.") }
        }
    }
    val links by produceState(emptyList<ShareManager.LinkUi>()) { while (true) { value = sl.share.snapshot(); delay(1000) } }
    var advanced by remember { mutableStateOf(false) }
    // HARDENED (fork): one-time consent before the shell console can be used.
    val consentPrefs = remember { ctx.getSharedPreferences("vaultx_consent", android.content.Context.MODE_PRIVATE) }
    var consoleConsent by remember { mutableStateOf(consentPrefs.getBoolean("console", false)) }
    if (!consoleConsent) {
        AlertDialog(
            onDismissRequest = { nav.popBackStack() },
            title = { Text("Shell console") },
            text = { Text("This console runs shell commands inside Vault X's sandbox (no root). Commands can read and change files the app can access, and start network tunnels. Only continue if you understand the commands you will run.") },
            confirmButton = {
                TextButton(onClick = {
                    consentPrefs.edit().putBoolean("console", true).apply(); consoleConsent = true
                }) { Text("I understand") }
            },
            dismissButton = { TextButton(onClick = { nav.popBackStack() }) { Text("Back") } }
        )
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Tunnel console") },
            navigationIcon = { IconButton({ nav.popBackStack() }) { Icon(Icons.Rounded.ArrowBack, "Back") } })
        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Status only: links are created with "New link" in the Share tab.
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Status", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (cf != null) "Tunnel program ready" else "Tunnel program (cloudflared) not found. The Gradle task may have been offline.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        if (links.isEmpty()) "No active links. Create one with New link in the Share tab."
                        else "${links.size} active link(s) · ${links.sumOf { it.online }} online",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    links.forEach { l ->
                        Text(
                            "• ${l.name}: ${if (l.paused) "paused" else l.status}" + (l.tunnelUrl?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                    url?.let { u ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(u, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton({ clipboard.setText(AnnotatedString(u)); Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show() }) { Text("Copy") }
                        }
                    }
                }
            }
            TextButton({ advanced = !advanced }) { Text(if (advanced) "Hide diagnostic tools" else "Diagnostic tools") }
            if (advanced) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("Local port") }, placeholder = { Text("8080") },
                        singleLine = true, modifier = Modifier.width(120.dp))
                    Button({
                        warnIfClosed(p.toInt())
                        run("\$CF tunnel --url http://127.0.0.1:$p --no-autoupdate --protocol http2")
                    }, Modifier.weight(1f)) { Text("Test tunnel → :$p") }
                    OutlinedButton({ proc?.destroy(); sl.share.ssh.stop("console"); lines.add("[stopped]") }) { Text("Stop") }
                }
                FilledTonalButton({
                    url = null
                    warnIfClosed(p.toInt())
                    lines.add("[ssh] connecting to localhost.run → :$p …")
                    scope.launch {
                        val d = sl.share.ssh.start("console", p.toInt()) { lines.add(it) }
                        runCatching { url = d.await() }.onFailure { lines.add("[ssh error] ${it.message}") }
                    }
                }, Modifier.fillMaxWidth()) { Text("Test SSH tunnel → :$p") }
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val presets = listOf(
                        "Version" to "\$CF --version",
                        "Binary info" to "ls -l \$CF",
                        "DNS check" to "ls -l /etc/resolv.conf; getprop net.dns1; getprop net.dns2",
                        "Network" to "ip -4 addr",
                        "Ping" to "ping -c 2 1.1.1.1",
                        "Env" to "env | sort"
                    )
                    items(presets) { (label, c) -> AssistChip({ run(c) }, { Text(label) }) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(cmd, { cmd = it }, singleLine = true, label = { Text("Command (\$CF = cloudflared)") },
                        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp), modifier = Modifier.weight(1f))
                    FilledTonalButton({ if (cmd.isNotBlank()) run(cmd) }) { Text("Run") }
                }
            }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({
                clipboard.setText(AnnotatedString(lines.joinToString("\n")))
                Toast.makeText(ctx, "Copied ${lines.size} lines", Toast.LENGTH_SHORT).show()
            }, Modifier.weight(1f)) { Text("Copy all log") }
            OutlinedButton({ lines.clear(); url = null }) { Text("Clear") }
        }
        Surface(Modifier.fillMaxSize().padding(12.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
            LazyColumn(state = list, contentPadding = PaddingValues(10.dp)) {
                items(lines.size) { i ->
                    // The log is written from background threads and can shrink (Clear / trimming) while this row is composed.
                    Text(lines.getOrNull(i).orEmpty(), fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 15.sp)
                }
            }
        }
    }
}
