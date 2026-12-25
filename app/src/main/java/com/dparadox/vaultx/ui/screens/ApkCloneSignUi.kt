package com.dparadox.vaultx.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.dparadox.vaultx.data.files.ApkCloneSign
import com.dparadox.vaultx.data.files.ApkManager
import com.dparadox.vaultx.data.files.FileOps
import kotlinx.coroutines.launch
import java.io.File

/** What the clone/sign dialogs need to know about the source APK. */
internal data class CloneSource(
    val apk: File,
    val split: Boolean,
    val label: String,
    val pkg: String?
)

/**
 * Clone dialog: new package name + app name, progress, then Install / Share / Done.
 * Used from the APK manager (installed apps and APK files) and the file selection menu.
 */
@Composable
internal fun CloneApkDialog(source: CloneSource, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var oldPkg by remember { mutableStateOf(source.pkg) }
    var newPkg by remember { mutableStateOf("") }
    var newLabel by remember { mutableStateOf(source.label + " Clone") }
    var progress by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(source.apk.path) {
        val pkg = oldPkg ?: ApkCloneSign.packageOf(source.apk)
        oldPkg = pkg
        if (pkg != null && newPkg.isEmpty()) newPkg = ApkCloneSign.suggestClonePackage(ctx, pkg)
    }

    val pkgError = when {
        newPkg.isBlank() -> null
        !ApkCloneSign.isValidPackage(newPkg.trim()) -> "Use a package name like com.example.app.clone1"
        newPkg.trim() == oldPkg -> "Same as the original package"
        else -> null
    }
    val canClone = progress == null && result == null && oldPkg != null && pkgError == null &&
        newPkg.isNotBlank() && newLabel.isNotBlank()

    AlertDialog(
        onDismissRequest = { if (progress == null) onDismiss() },
        title = { Text("Clone app") },
        text = {
            Column {
                when {
                    result != null -> {
                        Text("Clone ready: ${result!!.name}")
                        Text(
                            "Saved in Download/VaultX_APKs · ${FileOps.formatSize(result!!.length())}\n" +
                                "It installs beside the original with its own data. Apps that check their " +
                                "signature or Play Integrity may refuse to run as a clone.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                    progress != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(progress!!, Modifier.padding(start = 16.dp))
                    }
                    else -> {
                        Text(
                            "Original: ${source.label}${oldPkg?.let { " ($it)" } ?: ""}" +
                                if (source.split) "\nThis app is split into several APKs; cloning split apps is not supported yet." else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            newLabel, { newLabel = it }, singleLine = true,
                            label = { Text("Clone app name") }, modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            newPkg, { newPkg = it }, singleLine = true,
                            label = { Text("New package name") },
                            isError = pkgError != null,
                            supportingText = pkgError?.let { { Text(it) } },
                            modifier = Modifier.fillMaxWidth()
                        )
                        VxRedWarning(
                            "Warning: a clone is a different app with a different signature. " +
                                "Apps that check their signature or Play Integrity may refuse to run, and clone data is separate.",
                            Modifier.padding(top = 8.dp)
                        )
                        Text(
                            "Signed V1+V2+V3 with the VaultX key. The original app is not changed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                        error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                result != null -> TextButton({
                    ApkManager.install(ctx, result!!)
                    onDismiss()
                }) { Text("Install") }
                progress != null -> {}
                else -> TextButton(
                    onClick = {
                        error = null
                        progress = "Starting…"
                        scope.launch {
                            runCatching {
                                ApkCloneSign.clone(ctx, source.apk, source.split, newPkg.trim(), newLabel.trim()) {
                                    progress = it
                                }
                            }.onSuccess { result = it }
                                .onFailure { error = it.message ?: "Clone failed" }
                            progress = null
                        }
                    },
                    enabled = canClone
                ) { Text("Clone") }
            }
        },
        dismissButton = {
            when {
                result != null -> Row {
                    TextButton({ runCatching { ApkManager.share(ctx, result!!) }; onDismiss() }) { Text("Share") }
                    TextButton(onDismiss) { Text("Done") }
                }
                progress != null -> {}
                else -> TextButton(onDismiss) { Text("Cancel") }
            }
        }
    )
}

/** Sign dialog: choose V1 / V2 / V3 in any combination, sign with the VaultX key. */
@Composable
internal fun SignApkDialog(apk: File, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var v1 by remember { mutableStateOf(true) }
    var v2 by remember { mutableStateOf(true) }
    var v3 by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val schemes = ApkCloneSign.Schemes(v1, v2, v3)

    AlertDialog(
        onDismissRequest = { if (progress == null) onDismiss() },
        title = { Text("Sign APK") },
        text = {
            Column {
                when {
                    result != null -> {
                        Text("Signed APK ready: ${result!!.name}")
                        Text(
                            "${FileOps.formatSize(result!!.length())} · schemes ${schemes.label}\n" +
                                "Signed with the VaultX key, so it installs as a new app or updates an app " +
                                "previously signed with the same VaultX key — not over the original signature.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                    progress != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(progress!!, Modifier.padding(start = 16.dp))
                    }
                    else -> {
                        Text(apk.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        SchemeRow("V1 (JAR signing, old Android)", v1) { v1 = it }
                        SchemeRow("V2 (Android 7+)", v2) { v2 = it }
                        SchemeRow("V3 (Android 9+, key rotation)", v3) { v3 = it }
                        VxRedWarning(
                            "Warning: re-signing changes the app signature. It will not update the original app, " +
                                "and apps that check their signature may refuse to run.",
                            Modifier.padding(top = 8.dp)
                        )
                        Text(
                            "V1+V2+V3 works everywhere. V1 alone will not install on Android 11+ for new apps; " +
                                "V3 alone needs Android 9+.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                        error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                result != null -> TextButton({
                    ApkManager.install(ctx, result!!)
                    onDismiss()
                }) { Text("Install") }
                progress != null -> {}
                else -> TextButton(
                    onClick = {
                        error = null
                        progress = "Starting…"
                        scope.launch {
                            runCatching {
                                ApkCloneSign.sign(ctx, apk, schemes) { progress = it }
                            }.onSuccess { result = it }
                                .onFailure { error = it.message ?: "Signing failed" }
                            progress = null
                        }
                    },
                    enabled = v1 || v2 || v3
                ) { Text("Sign") }
            }
        },
        dismissButton = {
            when {
                result != null -> Row {
                    TextButton({ runCatching { ApkManager.share(ctx, result!!) }; onDismiss() }) { Text("Share") }
                    TextButton(onDismiss) { Text("Done") }
                }
                progress != null -> {}
                else -> TextButton(onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
private fun SchemeRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(label)
    }
}
