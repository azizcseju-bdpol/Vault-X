package com.dparadox.vaultx.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dparadox.vaultx.data.files.ApkDowngrade
import com.dparadox.vaultx.data.files.DowngradeInfo
import com.dparadox.vaultx.ui.components.MarinFace
import com.dparadox.vaultx.ui.components.MarinFaces
import com.dparadox.vaultx.ui.theme.LocalUiStyle
import com.dparadox.vaultx.ui.theme.UiStyle
import kotlinx.coroutines.launch
import java.io.File

/**
 * Downgrade dialog: installed version vs APK version, warnings, confirm, progress, result.
 * The target app is detected from the APK file itself. Used from the APK manager
 * (installed apps pick a matching APK file first; APK files downgrade directly)
 * and from the file selection menu.
 */
@Composable
internal fun DowngradeApkDialog(apk: File, onDismiss: () -> Unit, onDone: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember(apk.path) { mutableStateOf<DowngradeInfo?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(apk.path) { info = ApkDowngrade.inspect(ctx, apk) }

    val i = info
    val blocked: String? = when {
        i == null -> null
        i.bundle -> "This is a split-APK bundle (.${apk.extension.lowercase()}). Downgrading from a bundle is not supported yet — use a single .apk file."
        i.pkg == null -> "Cannot read this APK file, so its package is unknown."
        !i.installed -> "${i.label} is not installed, so there is nothing to downgrade. Use Install instead."
        i.splitInstalled -> "The installed app is split into several APKs. A single APK cannot replace it, so downgrading it this way is not supported."
        else -> null
    }
    val canDowngrade = i != null && blocked == null && progress == null && result == null

    AlertDialog(
        onDismissRequest = { if (progress == null) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (LocalUiStyle.current == UiStyle.MARIN) {
                    MarinFace(
                        when {
                            result != null -> MarinFaces.happy
                            error != null || blocked != null -> MarinFaces.upset
                            else -> MarinFaces.excited
                        },
                        size = 40.dp
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text("Downgrade app")
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    result != null -> Text(result!!)
                    progress != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(progress!!, Modifier.padding(start = 16.dp))
                    }
                    i == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text("Reading APK…", Modifier.padding(start = 16.dp))
                    }
                    else -> {
                        val d = i!!
                        Text(
                            "${d.label}\n${d.pkg ?: apk.name}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Installed: v${d.installedVersionName?.ifBlank { "?" } ?: "—"} (${d.installedVersionCode ?: "—"})\n" +
                                "This APK: v${d.apkVersionName.ifBlank { "?" }} (${d.apkVersionCode})" +
                                when {
                                    d.older -> "  ·  older"
                                    d.sameVersion -> "  ·  same version (reinstall)"
                                    d.installed -> "  ·  newer (this is an update)"
                                    else -> ""
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        VxRedWarning("Warning: downgrading through Shizuku / Root can make the app crash or lose data. Back up first.")
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Runs through Shizuku (or Root) with pm install -d -r, keeping app data.\n\n" +
                                "• The APK must be signed with the same key as the installed app, or Android refuses it.\n" +
                                "• Data is kept, but data written by the newer version can make the older version crash. " +
                                "Clearing the app's data may be needed afterwards.\n" +
                                "• System apps are harder: the downgrade may be refused" +
                                if (d.system) " — this is a system app." else ".",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        blocked?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 10.dp))
                        }
                        error?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .padding(top = 10.dp)
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                result != null -> TextButton({ onDone(); onDismiss() }) { Text("Done") }
                progress != null || i == null -> {}
                else -> TextButton(
                    onClick = {
                        val target = i ?: return@TextButton
                        error = null
                        progress = "Starting…"
                        scope.launch {
                            runCatching {
                                ApkDowngrade.downgrade(ctx, target) { progress = it }
                            }.onSuccess { result = it }
                                .onFailure { error = it.message ?: "Downgrade failed" }
                            progress = null
                        }
                    },
                    enabled = canDowngrade
                ) { Text("Downgrade") }
            }
        },
        dismissButton = {
            if (progress == null && result == null) TextButton(onDismiss) { Text("Cancel") }
        }
    )
}
