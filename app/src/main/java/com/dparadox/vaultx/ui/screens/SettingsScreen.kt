@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.dparadox.vaultx.ui.screens

import com.dparadox.vaultx.ui.components.VxSwitch

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdate
import android.os.Environment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.db.BackupFolder
import com.dparadox.vaultx.ui.components.MarinFace
import com.dparadox.vaultx.ui.components.MarinFaces
import com.dparadox.vaultx.ui.components.MarinToggle
import com.dparadox.vaultx.work.BackupScheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    val alt = com.dparadox.vaultx.ui.theme.LocalUiStyle.current != com.dparadox.vaultx.ui.theme.UiStyle.MAIN
    if (alt) {
        Row(
            Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val (icon, rawTint) = sectionIcon(title)
            // Pastel tints read well on dark; deepen them on light appearances.
            val tint = if (com.dparadox.vaultx.ui.theme.LocalVxDark.current) rawTint
                else androidx.compose.ui.graphics.lerp(rawTint, Color.Black, 0.42f)
            if (com.dparadox.vaultx.ui.theme.LocalUiStyle.current == com.dparadox.vaultx.ui.theme.UiStyle.MARIN) {
                MarinFace(MarinFaces.forLabel(title), size = 40.dp)
            } else {
                Box(
                    Modifier.size(38.dp).clip(CircleShape).background(tint.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) { Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp)) }
            }
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
    } else {
        com.dparadox.vaultx.ui.components.VxSectionLabel(title)
    }
    com.dparadox.vaultx.ui.components.VxCard(Modifier.fillMaxWidth()) { Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content) }
}

private fun sectionIcon(title: String): Pair<androidx.compose.ui.graphics.vector.ImageVector, Color> = when {
    title.contains("Theme") || title.contains("UI") ->
        Icons.Rounded.Palette to Color(0xFFCDBDFF)
    title.contains("Telegram") ->
        Icons.Rounded.Send to Color(0xFF9FD8FF)
    title.contains("domain", true) || title.contains("Share") ->
        Icons.Rounded.Language to Color(0xFF8FE3C0)
    title.contains("backup", true) || title.contains("Big files") ->
        Icons.Rounded.Backup to Color(0xFFFFC98F)
    title.contains("Recycle") ->
        Icons.Rounded.Delete to Color(0xFFFFB4AB)
    title.contains("System") || title.contains("Encrypted") || title.contains("Security") ->
        Icons.Rounded.Shield to Color(0xFFF2B8D8)
    title.contains("picker", true) ->
        Icons.Rounded.FolderOpen to Color(0xFFFFE08F)
    title.contains("update", true) ->
        Icons.Rounded.SystemUpdate to Color(0xFF9FD8FF)
    else ->
        Icons.Rounded.Info to Color(0xFFB9B0CC)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (com.dparadox.vaultx.ui.theme.LocalUiStyle.current == com.dparadox.vaultx.ui.theme.UiStyle.MARIN) {
            MarinFace(if (checked) MarinFaces.happy else MarinFaces.upset, size = 36.dp, grayscale = !checked)
            Spacer(Modifier.width(10.dp))
        }
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (com.dparadox.vaultx.ui.theme.LocalUiStyle.current == com.dparadox.vaultx.ui.theme.UiStyle.MARIN) {
            MarinToggle(checked, onChange)
        } else {
            VxSwitch(checked, onChange)
        }
    }
}

@Composable
fun SettingsScreen(nav: NavController) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as VaultXApp).sl }
    val s = sl.settings
    val scope = rememberCoroutineScope()

    val theme by s.theme.collectAsState("system")
    val liquidGlass by s.liquidGlass.collectAsState(true)
    val uiStyleKey by s.uiStyle.collectAsState("main")
    val wifi by s.wifiOnly.collectAsState(true)
    val charging by s.chargingOnly.collectAsState(false)
    val backupOn by s.backupEnabled.collectAsState(false)
    val interval by s.backupInterval.collectAsState("daily")
    // Channels that scheduled backup uploads to, and the folders of each one (stored in the upload database).
    val targets by sl.db.targetDao().all().collectAsState(emptyList())
    val targetFolders by sl.db.targetDao().allFolders().collectAsState(emptyList())
    val uploadDelay by s.uploadDelay.collectAsState("5s")
    val tunnelProto by s.tunnelProtocol.collectAsState("http2")
    val splitSize by s.splitSize.collectAsState("auto")
    val savedDomain by s.cfDomain.collectAsState("")
    val savedCfToken by s.cfTunnelToken.collectAsState("")
    val savedCfApi by s.cfApiToken.collectAsState("")
    var domainText by remember(savedDomain) { mutableStateOf(savedDomain) }
    var cfTokenText by remember(savedCfToken) { mutableStateOf(savedCfToken) }
    var cfApiText by remember(savedCfApi) { mutableStateOf(savedCfApi) }
    val domainCfg = com.dparadox.vaultx.share.DomainConfig.parse(domainText, cfTokenText, cfApiText)
    val trashDays by s.trashDays.collectAsState(30)
    val lock by s.appLock.collectAsState(false)

    var token by remember { mutableStateOf("") }
    var chat by remember { mutableStateOf("") }
    var base by remember { mutableStateOf("") }
    var cf by remember { mutableStateOf("") }
    var folderPickerFor by remember { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf(false) }
    val chatStored by s.tgChat.collectAsState("")
    val chatName by s.tgChatName.collectAsState("")
    LaunchedEffect(chatStored) { chat = chatStored }
    fun openUrl(u: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } }
    val versionName = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty() }
    var tdId by remember { mutableStateOf("") }
    var tdHash by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    val mode by s.tgMode.collectAsState("bot")
    val tdStep by sl.td.step.collectAsState()
    val tdErr by sl.td.error.collectAsState()
    val codeHint by sl.td.codeHint.collectAsState()
    val nextWay by sl.td.nextCodeWay.collectAsState()
    LaunchedEffect(Unit) {
        token = s.tgToken.first(); chat = s.tgChat.first(); base = s.tgBase.first(); cf = s.cfPath.first()
        tdId = s.tdApiId.first(); tdHash = s.tdApiHash.first()
    }

    fun reschedule() { scope.launch { BackupScheduler.apply(ctx, s) } }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.Rounded.ArrowBack, contentDescription = "Back") }
            Column {
                Text("Settings", style = MaterialTheme.typography.headlineSmall)
                Text("Telegram, appearance, security and storage", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Section("UI Style") {
            Text(
                "Choose the whole-app look. The app restarts after you pick a style, and every screen opens in the new UI. Light / Dark / AMOLED and Liquid Glass below work in every style. All features stay the same.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            com.dparadox.vaultx.ui.theme.UiStyle.values().forEach { style ->
                val selected = uiStyleKey == style.key
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                        .clickable(enabled = !selected) {
                            scope.launch {
                                s.setUiStyle(style.key)
                                Toast.makeText(ctx, "Restarting in ${style.label}…", Toast.LENGTH_SHORT).show()
                                kotlinx.coroutines.delay(350)
                                ctx.findActivity()?.recreate()
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = selected, onClick = null)
                    if (uiStyleKey == "marin" || style == com.dparadox.vaultx.ui.theme.UiStyle.MARIN) {
                        Spacer(Modifier.width(4.dp))
                        MarinFace(
                            MarinFaces.forLabel(style.label),
                            size = 40.dp,
                            grayscale = !selected
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(style.label, style = MaterialTheme.typography.titleSmall)
                        Text(
                            style.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (selected) Text("Current", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        Section("Theme") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("system" to "System", "light" to "Light", "dark" to "Dark", "amoled" to "AMOLED").forEach { (k, l) ->
                    FilterChip(theme == k, { scope.launch { s.setTheme(k) } }, { Text(l) })
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column {
                SwitchRow("Liquid Glass animation", liquidGlass) { scope.launch { s.setLiquidGlass(it) } }
                Text("Animated frosted glass surfaces and ambient light across the app", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Section("Telegram") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(mode == "bot", { scope.launch { s.setTgMode("bot") } }, { Text("Bot API") })
                FilterChip(mode == "tdlib", { scope.launch { s.setTgMode("tdlib") } }, { Text("TDLib (2 GB)") })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (targets.size > 1) "Upload channels (${targets.size})" else "Upload destination", style = MaterialTheme.typography.labelMedium)
                    Text(
                        if (targets.isNotEmpty()) targets.joinToString(", ") { it.title }
                        else chatName.ifBlank { if (chat.isBlank()) "Saved Messages / not chosen" else chat },
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                FilledTonalButton({ picker = true }) { Text("Choose / create") }
            }
            if (mode == "bot") OutlinedTextField(chat, { chat = it }, label = { Text("Chat ID (optional, or use Choose)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (picker) ChatPickerDialog(sl) { picker = false }
            if (mode == "bot") {
                Text("Create a bot with @BotFather, add it to your channel/group as admin, paste its token and the chat ID. Limits: 50 MB up / 20 MB down.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(token, { token = it }, label = { Text("Bot token") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(base, { base = it }, label = { Text("Bot API base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text("Default: official server. Use your own telegram-bot-api server to lift the limits.") })
                Button({
                    scope.launch {
                        s.setTgToken(token); s.setTgChat(chat); s.setTgBase(base)
                        sl.telegram.getMe().fold({ Toast.makeText(ctx, "Saved. Bot: @$it", Toast.LENGTH_LONG).show() },
                            { Toast.makeText(ctx, "Saved, but: ${it.message}", Toast.LENGTH_LONG).show() })
                    }
                }) { Text("Save & test") }
            } else {
                VxRedWarning("Warning: TDLib logs in as your own Telegram account. Never share your API hash or login code.")
                Text("Uses your own Telegram account (files up to 2 GB). Get API ID and API hash once from my.telegram.org → API development tools.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(tdId, { tdId = it.filter(Char::isDigit) }, label = { Text("API ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(tdHash, { tdHash = it }, label = { Text("API hash") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ scope.launch { s.setTdApiId(tdId); s.setTdApiHash(tdHash); s.setTgChat(chat); sl.td.start() } }) { Text("Save & start login") }
                    if (tdStep == com.dparadox.vaultx.data.telegram.TdlibClient.Step.READY) OutlinedButton({ sl.td.logout() }) { Text("Log out") }
                }
                Text("Status: ${tdStep.name.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                when (tdStep) {
                    com.dparadox.vaultx.data.telegram.TdlibClient.Step.WAIT_PHONE -> {
                        OutlinedTextField(phone, { phone = it }, label = { Text("Phone (+8801…)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Button({ sl.td.submitPhone(phone) }) { Text("Send code") }
                    }
                    com.dparadox.vaultx.data.telegram.TdlibClient.Step.WAIT_CODE -> {
                        if (codeHint.isNotBlank()) Text(codeHint, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(code, { code = it.filter(Char::isDigit) }, label = { Text("Login code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ sl.td.submitCode(code) }) { Text("Confirm code") }
                            OutlinedButton({ sl.td.resendCode() }) { Text(if (nextWay.isNotBlank()) "Resend via ${nextWay.substringBefore(" (")}" else "Resend code") }
                        }
                    }
                    com.dparadox.vaultx.data.telegram.TdlibClient.Step.WAIT_PASSWORD -> {
                        OutlinedTextField(pass, { pass = it }, label = { Text("2-step password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        Button({ sl.td.submitPassword(pass) }) { Text("Confirm password") }
                    }
                    else -> {}
                }
                tdErr?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }

        Section("Telegram upload delay") {
            Text(
                "Waits between two files so Telegram does not answer with a flood wait. If Telegram still asks for a pause, Vault X waits exactly that long and retries the file.",
                style = MaterialTheme.typography.bodySmall
            )
            VxRedWarning("Warning: with no pause, Telegram flood waits can block uploads for a long time. 5s is the safe default.")
            FloodDelayPicker(uploadDelay) { v -> scope.launch { s.setUploadDelay(v) } }
        }

        Section("Custom domain (Cloudflare)") {
            VxRedWarning("Warning: a domain link is public to anyone who has it, and the tokens below control your Cloudflare tunnel. Never share them.")
            Text(
                "Optional. With a domain on Cloudflare, share links look like https://random.yourdomain.com and stay stable. " +
                    "Without it, “Free temporary” links (random trycloudflare.com address) are used. You choose per link when you create it.",
                style = MaterialTheme.typography.bodySmall
            )
            Text("One-time setup", style = MaterialTheme.typography.labelLarge)
            Text("1. Cloudflare dashboard → Zero Trust → Networks → Tunnels → Create a tunnel (Cloudflared). Copy the token (or the whole install command) into “Tunnel token” below. You do not need to install anything or add public hostnames; Vault X manages them.", style = MaterialTheme.typography.bodySmall)
            Text("2. Cloudflare DNS for your domain → add a record: Type CNAME, Name *, Target = the value shown below, Proxy status ON.", style = MaterialTheme.typography.bodySmall)
            Text("3. My Profile → API Tokens → Create Token → Custom: permission Account · Cloudflare Tunnel · Edit. Paste it into “API token”.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(domainText, { domainText = it }, label = { Text("Domain (example.com)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                cfTokenText, { cfTokenText = it }, label = { Text("Tunnel token") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                cfApiText, { cfApiText = it }, label = { Text("API token (Tunnel · Edit)") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()
            )
            if (domainCfg != null) {
                Text("DNS record to add: CNAME  *  →  ${domainCfg.cnameTarget}  (proxied)", style = MaterialTheme.typography.bodySmall)
            } else if (domainText.isNotBlank() || cfTokenText.isNotBlank()) {
                Text("Fill in a valid domain, the tunnel token and the API token.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    scope.launch {
                        s.setCfDomain(com.dparadox.vaultx.share.DomainConfig.cleanDomain(domainText))
                        s.setCfTunnelToken(com.dparadox.vaultx.share.DomainConfig.extractToken(cfTokenText) ?: cfTokenText)
                        s.setCfApiToken(cfApiText)
                        Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Save") }
                OutlinedButton({
                    val cfg = domainCfg
                    if (cfg == null) { Toast.makeText(ctx, "Fill in the domain and both tokens first", Toast.LENGTH_LONG).show() }
                    else scope.launch {
                        val r = runCatching { com.dparadox.vaultx.share.CloudflareApi.tunnelInfo(okhttp3.OkHttpClient(), cfg) }
                        Toast.makeText(ctx, r.fold({ "Tunnel found: $it" }, { "Check failed: ${it.message}" }), Toast.LENGTH_LONG).show()
                    }
                }) { Text("Test") }
                if (savedDomain.isNotBlank()) {
                    TextButton({
                        scope.launch { s.setCfDomain(""); s.setCfTunnelToken(""); s.setCfApiToken("") }
                    }) { Text("Remove") }
                }
            }
        }

        Section("Big files (split into parts)") {
            Text(
                "A file bigger than one Telegram message can carry (50 MB with the normal Bot API, about 2 GB with TDLib or your own Bot API server) is cut into parts " +
                    "named name.part001of012 and uploaded one by one. If the upload stops, it continues with the next part. Restore joins the parts again. " +
                    "“auto” uses the largest part possible; smaller parts resume in smaller steps.",
                style = MaterialTheme.typography.bodySmall
            )
            SplitPicker(splitSize) { v -> scope.launch { s.setSplitSize(v) } }
        }

        Section("Auto backup → Telegram") {
            SwitchRow("Enable scheduled backup", backupOn) { scope.launch { s.setBackupEnabled(it); reschedule() } }
            SwitchRow("Wi-Fi only (uploads and backups)", wifi) { scope.launch { s.setWifiOnly(it); reschedule() } }
            SwitchRow("Only while charging", charging) { scope.launch { s.setChargingOnly(it); reschedule() } }
            Text("Run backup", style = MaterialTheme.typography.labelLarge)
            IntervalPicker(interval) { v -> scope.launch { s.setBackupInterval(v); reschedule() } }
            Text("Channels and their folders", style = MaterialTheme.typography.labelLarge)
            Text(
                "Each channel has its own folders. Files from a channel's folders go to that channel only. " +
                    "Tick more channels in Telegram → Upload destination → Choose / create.",
                style = MaterialTheme.typography.bodySmall
            )
            if (targets.isEmpty()) {
                Text("No channel selected yet. Tap “Choose / create” in the Telegram section and tick one or more channels.", style = MaterialTheme.typography.bodySmall)
            }
            targets.forEach { t ->
                val fs = targetFolders.filter { it.chatId == t.chatId }.map { it.path }
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(t.title, style = MaterialTheme.typography.titleSmall)
                        fs.forEach { f ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(f, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                IconButton({ scope.launch { sl.db.targetDao().removeFolder(t.chatId, f); reschedule() } }) { Icon(Icons.Rounded.Close, "Remove") }
                            }
                        }
                        if (fs.isEmpty()) Text("No folders selected yet. Add one or more folders to back up to this channel.", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton({ folderPickerFor = t.chatId }) { Icon(Icons.Rounded.CreateNewFolder, null); Spacer(Modifier.width(6.dp)); Text("Add folder") }
                    }
                }
            }
            folderPickerFor?.let { cid ->
                val root = Environment.getExternalStorageDirectory()
                FolderPickerDialog(root, root, { folderPickerFor = null }) { picked ->
                    folderPickerFor = null
                    scope.launch { sl.db.targetDao().addFolder(BackupFolder(cid, picked.absolutePath)); reschedule() }
                }
            }
        }

        Section("Share / Cloudflare") {
            Text("Tunnel protocol", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("http2", "quic", "auto").forEach { pr ->
                    FilterChip(tunnelProto == pr, { scope.launch { s.setTunnelProtocol(pr) } }, label = { Text(pr) })
                }
            }
            Text(
                "http2 is the safe default. quic is often faster and steadier on mobile networks; if new links stop opening, switch back to http2. Applies to links created after the change.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(cf, { cf = it }, label = { Text("cloudflared path (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("Leave empty to use the binary bundled as libcloudflared.so (see README).") })
            OutlinedButton({ scope.launch { s.setCfPath(cf); Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show() } }) { Text("Save") }
        }

        Section("Recycle bin auto-cleanup") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(7 to "7 days", 15 to "15 days", 30 to "30 days", 0 to "Never").forEach { (d, l) ->
                    FilterChip(trashDays == d, { scope.launch { s.setTrashDays(d) } }, { Text(l) })
                }
            }
            OutlinedButton({ nav.navigate("trash") }) { Text("Open recycle bin") }
        }

        Section("System file access (Root / Shizuku)") {
            val priv by s.privMode.collectAsState("off")
            var privTick by remember { mutableIntStateOf(0) }
            val pa = com.dparadox.vaultx.data.files.PrivilegedAccess
            // HARDENED (fork): explicit consent dialog before Root/Shizuku can be enabled.
            var pendingPriv by remember { mutableStateOf<String?>(null) }
            pendingPriv?.let { target ->
                AlertDialog(
                    onDismissRequest = { pendingPriv = null },
                    title = { Text(if (target == "root") "Enable root access?" else "Enable Shizuku access?") },
                    text = { Text("Vault X will be able to read, change and delete files in Android/data and Android/obb" +
                        (if (target == "root") " by running commands as root." else " through Shizuku's privileged service.") +
                        " A mistake here can break other apps. Only continue if you understand this.") },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingPriv = null
                            scope.launch {
                                if (target == "root") {
                                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { pa.rootAvailable() }
                                    if (ok) { s.setPrivMode("root"); Toast.makeText(ctx, "Root access enabled", Toast.LENGTH_SHORT).show() }
                                    else Toast.makeText(ctx, "Root is not available, or Vault X was denied", Toast.LENGTH_LONG).show()
                                } else {
                                    s.setPrivMode("shizuku")
                                    if (pa.shizukuRunning() && !pa.shizukuGranted()) pa.shizukuRequest()
                                }
                                privTick++
                            }
                        }) { Text("Enable") }
                    },
                    dismissButton = { TextButton(onClick = { pendingPriv = null }) { Text("Cancel") } }
                )
            }
            val status by produceState("Checking…", priv, privTick) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    when (priv) {
                        "root" -> if (pa.rootAvailable()) "Root: granted" else "Root: not available or denied. Grant Vault X in your root manager, then tap Check again."
                        "shizuku" -> when {
                            !pa.shizukuInstalled(ctx.packageManager, ctx.packageName) -> "Shizuku app is not installed."
                            !pa.shizukuRunning() -> "Shizuku is installed but not running. Start it (Wireless debugging or root), then tap Check again."
                            !pa.shizukuGranted() -> "Shizuku is running. Permission for Vault X is not granted yet — tap Grant."
                            else -> "Shizuku: granted"
                        }
                        else -> "Off — Android/data and Android/obb stay hidden, like in any normal app."
                    }
                }
            }
            VxRedWarning("Warning: Root / Shizuku gives Vault X system-level file access. Deleting system or app files there can break apps or Android.")
            Text(
                "Android 11+ hides Android/data and Android/obb from every normal app. With Root or Shizuku, Vault X can list, open, copy, " +
                    "rename and delete files there (a Android/data shortcut appears on the Files screen). Only turn this on if you know what you are changing.",
                style = MaterialTheme.typography.bodySmall
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(priv == "off", { scope.launch { s.setPrivMode("off") } }, { Text("Off") })
                FilterChip(priv == "root", { if (priv != "root") pendingPriv = "root" }, { Text("Root") })
                FilterChip(priv == "shizuku", { if (priv != "shizuku") pendingPriv = "shizuku" }, { Text("Shizuku") })
            }
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ privTick++ }) { Text("Check again") }
                if (priv == "shizuku") {
                    Button({
                        if (pa.shizukuRunning()) { pa.shizukuRequest(); scope.launch { kotlinx.coroutines.delay(1500); privTick++ } }
                        else {
                            val pkg = pa.shizukuPackage(ctx.packageManager, ctx.packageName)
                            val i = pkg?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
                            if (i != null) runCatching { ctx.startActivity(i) } else openUrl("https://shizuku.rikka.app/download/")
                        }
                    }) { Text(if (pa.shizukuRunning()) "Grant" else "Open Shizuku") }
                }
            }
        }

        Section("Encrypted upload") { EncryptedUploadControls(sl) }

        Section("File picker for other apps") {
            val da = com.dparadox.vaultx.data.files.DocumentsAccess
            var docsOn by remember { mutableStateOf(da.isEnabled(ctx)) }
            SwitchRow("Show Vault X in other apps' file picker", docsOn) { docsOn = it; da.setEnabled(ctx, it) }
            Text(
                "When on, Vault X appears under \"Browse files in other apps\" in the Android file picker, so other apps can pick files " +
                    "from your internal storage through it. Read-only: they can open files but not change or delete them. " +
                    "Turn it off when you do not need it.",
                style = MaterialTheme.typography.bodySmall
            )
        }

        Section("Security") {
            SwitchRow("App lock (biometric / device PIN)", lock) { scope.launch { s.setAppLock(it) } }
            OutlinedButton({ nav.navigate("vault") }) { Text("Open secret vault") }
            Text("Bot token is encrypted with an Android Keystore key. Vault files use AES-256-GCM.", style = MaterialTheme.typography.bodySmall)
        }
        Section("App updates") { UpdatesControls(sl) }
        Section("Help & about") {
            Button({ nav.navigate("help") }, Modifier.fillMaxWidth()) { Text("How to use Vault X") }
            OutlinedButton({ nav.navigate("privacy") }, Modifier.fillMaxWidth()) { Text("Privacy policy & terms") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                com.dparadox.vaultx.ui.components.VxLogoMark(size = 40.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Vault X $versionName", style = MaterialTheme.typography.titleSmall)
                    Text("Developer: D.Paradox")
                }
            }
            OutlinedButton({ openUrl("https://t.me/paradoxical_store") }, Modifier.fillMaxWidth()) { Text("Official Telegram channel") }
            Text("t.me/paradoxical_store", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            OutlinedButton({ openUrl("https://t.me/Parad0x1905006") }, Modifier.fillMaxWidth()) { Text("Developer on Telegram") }
            Text("t.me/Parad0x1905006", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
        Spacer(Modifier.height(40.dp))
    }
}


/**
 * Pause between two Telegram uploads: off, 3s, 5s (default on first connect), 10s, 40s, 5m, 1h,
 * or a custom value like 40s, 5m, 1h (max 24h). Kept here so the 5s preset is always offered.
 */
@Composable
private fun FloodDelayPicker(current: String, onApply: (String) -> Unit) {
    val presets = listOf("off", "3s", "5s", "10s", "40s", "5m", "1h")
    var custom by remember(current) { mutableStateOf(if (current in presets) "" else current) }
    val bad = custom.isNotBlank() && com.dparadox.vaultx.work.Intervals.parseSeconds(custom) == null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { preset ->
                FilterChip(
                    current == preset,
                    { onApply(preset) },
                    label = { Text(if (preset == "5s") "5s (recommended)" else preset) }
                )
            }
        }
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                custom, { custom = it.trim() }, singleLine = true, isError = bad, modifier = Modifier.weight(1f),
                label = { Text("Custom delay") },
                supportingText = { Text(if (bad) "Use a number + s, m or h (max 24h)." else "Examples: 40s, 5m, 1h") }
            )
            FilledTonalButton(
                { onApply(custom.lowercase()) },
                enabled = custom.isNotBlank() && !bad,
                modifier = Modifier.padding(top = 8.dp)
            ) { Text("Set") }
        }
        Text(
            "Now: ${com.dparadox.vaultx.work.Intervals.describeSeconds(current)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
    }
}
