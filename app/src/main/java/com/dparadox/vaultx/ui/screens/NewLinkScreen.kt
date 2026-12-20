@file:OptIn(ExperimentalMaterial3Api::class)

package com.dparadox.vaultx.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.data.files.SortMode
import com.dparadox.vaultx.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Create a share link: turn the public tunnel on/off, then pick files/folders with Vault X's own browser
 * (no external file manager / system picker). Folder row: tap to open, checkbox to select.
 */
@Composable
fun NewLinkScreen(nav: NavController, main: MainViewModel) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as VaultXApp).sl }
    val domainText by sl.settings.cfDomain.collectAsState("")
    val domainToken by sl.settings.cfTunnelToken.collectAsState("")
    val domainApi by sl.settings.cfApiToken.collectAsState("")
    val domainReady = domainText.isNotBlank() && domainToken.isNotBlank() && domainApi.isNotBlank()
    var picked by rememberSaveable { mutableStateOf("") }
    // "My domain" is the default when it is set up, otherwise the free temporary link.
    val mode = picked.ifEmpty { if (domainReady) "domain" else "quick" }
    val tunnel = mode != "local"
    var user by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var minutes by remember { mutableIntStateOf(30) }
    var custom by remember { mutableStateOf("") }
    var cur by remember { mutableStateOf<File?>(null) }
    var selected by remember { mutableStateOf(main.shareDraft.orEmpty().toSet()) }

    val volumes by produceState(emptyList<FileOps.Volume>()) { value = withContext(Dispatchers.IO) { runCatching { FileOps.volumes(ctx) }.getOrDefault(emptyList()) } }
    val entries by produceState(emptyList<File>(), cur) {
        val d = cur
        value = if (d == null) emptyList() else withContext(Dispatchers.IO) { FileOps.list(d, false, SortMode.DATE) }
    }

    fun toggle(f: File) {
        selected = if (f.path in selected) selected - f.path else selected + f.path
        main.shareDraft = selected.toList().ifEmpty { null }
    }
    fun up(): Boolean {
        val c = cur ?: return false
        val p = c.parentFile
        cur = if (volumes.any { it.root == c } || p == null) null else p
        return true
    }
    BackHandler { if (!up()) nav.popBackStack() }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("New share link") },
            navigationIcon = { IconButton({ if (!up()) nav.popBackStack() }) { Icon(Icons.Rounded.ArrowBack, "Back") } })

        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Link type", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(mode == "domain", {
                    if (domainReady) picked = "domain"
                    else Toast.makeText(ctx, "Set up your domain in Settings → Custom domain first", Toast.LENGTH_LONG).show()
                }, label = { Text("My domain") })
                FilterChip(mode == "quick", { picked = "quick" }, label = { Text("Free temporary") })
                FilterChip(mode == "local", { picked = "local" }, label = { Text("Local only") })
            }
            Text(
                when (mode) {
                    "domain" -> "Public link on your own domain (https://random.${domainText.ifBlank { "yourdomain.com" }}). Anyone with the link can open it."
                    "quick" -> "Public link on a free trycloudflare.com address that changes every time. Anyone with the link can open it."
                    else -> "Only devices on your Wi-Fi"
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(user, { user = it }, label = { Text("Username (optional)") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(pw, { pw = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.weight(1f),
                    isError = user.isNotBlank() && pw.isBlank())
            }
            Text("Leave both empty for an open link. Password only = anyone with the password. Username + password = both required.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listOf(10, 30, 60, 120, 240)) { m ->
                        FilterChip(minutes == m && custom.isBlank(), { minutes = m; custom = "" }, { Text(if (m < 60) "${m}m" else "${m / 60}h") })
                    }
                }
                OutlinedTextField(custom, { custom = it.filter(Char::isDigit) }, placeholder = { Text("min") }, singleLine = true, modifier = Modifier.width(84.dp))
            }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Text(
            if (cur == null) "Choose what to share" else cur!!.path,
            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(16.dp, 10.dp)
        )

        if (selected.isNotEmpty()) Text(
            "Selected: " + selected.map { File(it).name }.take(3).joinToString(", ") + if (selected.size > 3) " +${selected.size - 3} more" else "",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 2,
            modifier = Modifier.padding(16.dp, 0.dp, 16.dp, 6.dp)
        )
        LazyColumn(Modifier.weight(1f)) {
            if (cur == null) {
                items(volumes) { v ->
                    ListItem(
                        modifier = Modifier.clickable { cur = v.root },
                        headlineContent = { Text(v.name) },
                        supportingContent = { Text("${FileOps.formatSize(v.free)} free") },
                        leadingContent = { Icon(Icons.Rounded.Storage, null) })
                }
            } else {
                items(entries, key = { it.path }, contentType = { "row" }) { f ->
                    ListItem(
                        modifier = Modifier.clickable { if (f.isDirectory) cur = f else toggle(f) },
                        headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(if (f.isDirectory) "Folder" else FileOps.formatSize(f.length())) },
                        leadingContent = { FileThumb(f, 40) },
                        trailingContent = { Checkbox(f.path in selected, { toggle(f) }) },
                        colors = ListItemDefaults.colors(containerColor = if (f.path in selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent))
                }
            }
        }

        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${selected.size} selected", style = MaterialTheme.typography.titleSmall)
                    if (selected.isNotEmpty()) TextButton({ selected = emptySet(); main.shareDraft = null }, contentPadding = PaddingValues(0.dp)) { Text("Clear selection") }
                }
                Button(enabled = selected.isNotEmpty() && !(user.isNotBlank() && pw.isBlank()) && !(tunnel && pw.isBlank()), onClick = {
                    val list = selected.toList()
                    val m = custom.toIntOrNull()?.coerceIn(1, 10080) ?: minutes
                    val pass = pw.ifBlank { null }
                    val uname = user.ifBlank { null }
                    val linkMode = mode
                    main.shareDraft = null; main.tab = 2
                    sl.scope.launch {
                        sl.share.create(list, uname, pass, m, linkMode).onFailure { e ->
                            withContext(Dispatchers.Main) { Toast.makeText(ctx, e.message ?: "Failed", Toast.LENGTH_LONG).show() }
                        }
                    }
                    nav.popBackStack()
                }) { Text(if (tunnel) "Create public link" else "Create link") }
            }
        }
    }
}
