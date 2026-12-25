@file:OptIn(ExperimentalMaterial3Api::class)

package com.dparadox.vaultx.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.navigation.NavController
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.files.AppCache
import com.dparadox.vaultx.data.files.CacheCleaner
import com.dparadox.vaultx.data.files.CacheState
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.data.files.PrivilegedAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Cache cleaner: total before cleaning, total after, and for every app how much cache it had and how much was freed. */
@Composable
fun CacheCleanerScreen(nav: NavController) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as VaultXApp).sl }
    val state by CacheCleaner.state.collectAsState()
    val priv by sl.settings.privMode.collectAsState("off")

    LaunchedEffect(priv) {
        // always start from a fresh measurement when the screen opens
        CacheCleaner.reset()
        CacheCleaner.scan(ctx)
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Cache cleaner") },
            navigationIcon = { IconButton({ nav.popBackStack() }) { Icon(Icons.Rounded.ArrowBack, "Back") } },
            actions = { IconButton(enabled = !CacheCleaner.busy, onClick = { CacheCleaner.reset(); CacheCleaner.scan(ctx) }) { Icon(Icons.Rounded.Refresh, "Scan again") } }
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            VxRedWarning(
                "Warning: cleaning cache can log out apps that keep their session in cache, " +
                    "and they will need to sign in again.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            if (priv == "off") {
                AccessCard(nav)
            }
            when (val s = state) {
                is CacheState.Idle -> Unit
                is CacheState.Scanning -> Busy(s.text, null)
                is CacheState.Cleaning -> Busy(s.text, s.done.toFloat() / s.total.coerceAtLeast(1))
                is CacheState.Error -> {
                    Card(Modifier.fillMaxWidth().padding(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(s.msg, color = MaterialTheme.colorScheme.onErrorContainer)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton({ CacheCleaner.reset(); CacheCleaner.scan(ctx) }) { Text("Try again") }
                                if (s.needsAccess) {
                                    OutlinedButton({ nav.navigate("settings") }) { Text("Settings") }
                                    OutlinedButton({ runCatching { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text("Usage access") }
                                }
                            }
                        }
                    }
                }
                is CacheState.Ready -> ReadyView(
                    s = s,
                    canClean = priv != "off",
                    onClean = { picked -> CacheCleaner.clean(ctx, sl.transfers.state.value.active, picked) }
                )
                is CacheState.Done -> {
                    Summary(
                        title = "Cleaned " + formatSize((s.before - s.after).coerceAtLeast(0)),
                        sub = "Before ${formatSize(s.before)}  →  after ${formatSize(s.after)}  •  ${s.apps.count { it.freed > 0 }} of ${s.apps.size} apps cleaned",
                        action = { OutlinedButton({ CacheCleaner.reset(); CacheCleaner.scan(ctx) }) { Text("Scan again") } }
                    )
                    AppList(s.apps, cleaned = true)
                }
            }
        }
    }
}

private fun formatSize(b: Long) = FileOps.formatSize(b)

/** Checklist of every app (user + system) with a cache: the person picks which ones are cleaned. */
@Composable
private fun ReadyView(s: CacheState.Ready, canClean: Boolean, onClean: (Set<String>) -> Unit) {
    var sel by remember(s) { mutableStateOf(s.apps.map { it.pkg }.toSet()) }
    var filter by remember { mutableStateOf(0) } // 0 = all, 1 = user apps, 2 = system apps
    val userCount = s.apps.count { !it.system }
    val sysCount = s.apps.count { it.system }
    val shown = remember(s, filter) {
        s.apps.filter { when (filter) { 1 -> !it.system; 2 -> it.system; else -> true } }
    }
    val selSize = s.apps.filter { it.pkg in sel }.sumOf { it.before }
    val shownSelected = shown.count { it.pkg in sel }

    VxRedWarning(
        "Warning: selected apps may be logged out if they keep their session in cache.",
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )
    Summary(
        title = formatSize(selSize),
        sub = "${sel.size} of ${s.apps.size} apps selected",
        action = {
            Button(enabled = sel.isNotEmpty() && selSize > 0 && canClean, onClick = { onClean(sel) }) {
                Icon(Icons.Rounded.CleaningServices, null); Spacer(Modifier.width(8.dp)); Text("Clean selected")
            }
        }
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(filter == 0, { filter = 0 }, label = { Text("All (${s.apps.size})") })
        FilterChip(filter == 1, { filter = 1 }, label = { Text("User ($userCount)") })
        FilterChip(filter == 2, { filter = 2 }, label = { Text("System ($sysCount)") })
    }
    Row(
        Modifier.fillMaxWidth().clickable(enabled = shown.isNotEmpty()) {
            val keys = shown.map { it.pkg }
            sel = if (shownSelected == shown.size) sel - keys.toSet() else sel + keys
        }.padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TriStateCheckbox(
            state = when { shown.isEmpty() || shownSelected == 0 -> ToggleableState.Off; shownSelected == shown.size -> ToggleableState.On; else -> ToggleableState.Indeterminate },
            onClick = null
        )
        Spacer(Modifier.width(12.dp))
        Text("Select all shown", style = MaterialTheme.typography.labelLarge)
    }
    HorizontalDivider()
    if (shown.isEmpty()) {
        Text("No app has any cache.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.outline)
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), modifier = Modifier.fillMaxSize()) {
        items(shown, key = { it.pkg }, contentType = { "row" }) { a ->
            val checked = a.pkg in sel
            ListItem(
                modifier = Modifier.clickable { sel = if (checked) sel - a.pkg else sel + a.pkg },
                leadingContent = { AppIcon(a.pkg) },
                headlineContent = { Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text((if (a.system) "System • " else "") + a.pkg, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatSize(a.before), style = MaterialTheme.typography.labelLarge)
                        Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            )
        }
    }
}

@Composable
private fun AccessCard(nav: NavController) {
    Card(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Root or Shizuku needed", style = MaterialTheme.typography.titleSmall)
            Text(
                "Android does not let a normal app clear other apps' cache. Turn on Root or Shizuku in Settings → System file access " +
                    "and Vault X cleans every app's cache in the background.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton({ nav.navigate("settings") }) { Text("Open settings") }
        }
    }
}

@Composable
private fun Busy(text: String, progress: Float?) {
    Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text, style = MaterialTheme.typography.titleSmall)
        if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
        Text("This goes on in the background. You can leave this screen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Summary(title: String, sub: String, action: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.headlineMedium)
            Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            action()
        }
    }
}

@Composable
private fun AppList(apps: List<AppCache>, cleaned: Boolean) {
    if (apps.isEmpty()) {
        Text("No app has any cache.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.outline)
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), modifier = Modifier.fillMaxSize()) {
        items(apps, key = { it.pkg }, contentType = { "row" }) { a ->
            ListItem(
                leadingContent = { AppIcon(a.pkg) },
                headlineContent = { Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = {
                    Text(
                        if (!cleaned) a.pkg
                        else if (a.freed > 0) "Had ${formatSize(a.before)}  •  cleaned ${formatSize(a.freed)}"
                        else "Had ${formatSize(a.before)}  •  could not be cleaned",
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                },
                trailingContent = {
                    if (!cleaned) Text(formatSize(a.before), style = MaterialTheme.typography.labelLarge)
                    else if (a.freed > 0) Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                    else Icon(Icons.Rounded.RemoveCircleOutline, null, tint = MaterialTheme.colorScheme.outline)
                }
            )
        }
    }
}

@Composable
private fun AppIcon(pkg: String) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>(ThumbCache.get("appicon:$pkg")?.asImageBitmap(), pkg) {
        if (value == null) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96) }.getOrNull()
            }
            if (loaded != null) ThumbCache.put("appicon:$pkg", loaded)
            value = loaded?.asImageBitmap()
        }
    }
    Box(Modifier.size(40.dp), Alignment.Center) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize()) } ?: Icon(Icons.Rounded.Android, null)
    }
}
