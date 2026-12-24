@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.dparadox.vaultx.ui.screens

import com.dparadox.vaultx.ui.components.VxSwitch

import android.os.Environment
import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.dparadox.vaultx.ServiceLocator
import com.dparadox.vaultx.security.EncKeyring
import com.dparadox.vaultx.security.KeystoreFile
import com.dparadox.vaultx.security.VxCrypt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Writes the password-locked keystore of [e] to Download/VaultX_Keystore and returns the file. */
private fun saveKeystoreCopy(e: EncKeyring.Entry): File {
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "VaultX_Keystore").apply { mkdirs() }
    return File(dir, "vaultx-${e.kid}${KeystoreFile.EXT}").also { it.writeText(e.wrapped) }
}


/** Locked 10-second warning gate shown before encrypted upload can be turned ON anywhere. */
@Composable
internal fun EncryptedCountdownDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    var countdown by remember { mutableIntStateOf(10) }
    BackHandler(enabled = countdown > 0) { }
    LaunchedEffect(Unit) {
        countdown = 10
        while (countdown > 0) { delay(1000); countdown-- }
    }
    AlertDialog(
        onDismissRequest = { if (countdown == 0) onDismiss() },
        title = { Text("Encrypted upload") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "WARNING: If you lose the keystore file or password, restore will NEVER be possible.",
                    color = Color.Red, fontWeight = FontWeight.ExtraBold,
                    fontStyle = FontStyle.Italic, style = MaterialTheme.typography.titleLarge
                )
                if (countdown > 0) {
                    Text("Read this carefully. You can continue in $countdown s.", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress = { (10 - countdown) / 10f }, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (countdown == 0) TextButton(onConfirm) { Text("I understand, turn on") }
        },
        dismissButton = { TextButton(onDismiss, enabled = countdown == 0) { Text("Cancel") } }
    )
}

/**
 * Settings → Encrypted upload. With the switch on, every file is encrypted before it is uploaded, using a key that
 * is locked in a keystore file with the user's password. The user keeps a copy of that file; on a new phone it is
 * imported again (file + password) and restored files are decrypted automatically.
 */
@Composable
internal fun EncryptedUploadControls(sl: ServiceLocator) {
    val ctx = LocalContext.current
    val s = sl.settings
    val scope = rememberCoroutineScope()
    val enabled by s.encEnabled.collectAsState(false)
    val ring by s.encRing.collectAsState(EncKeyring.EMPTY)
    val active = ring.activeEntry()
    var createDialog by remember { mutableStateOf(false) }
    // Turning encrypted upload ON always goes through a locked 10-second warning countdown first.
    var countdownDialog by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(10) }
    var importText by remember { mutableStateOf<String?>(null) }

    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_LONG).show()

    var showPicker by remember { mutableStateOf(false) }
    if (showPicker) InAppFilePicker("Choose your keystore file", multi = false, onDismiss = { showPicker = false }) { f ->
        showPicker = false
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    f.first().bufferedReader().use { r ->
                        val buf = CharArray(65536)
                        val n = r.read(buf)
                        String(buf, 0, maxOf(n, 0))   // a keystore is tiny; anything bigger is not one
                    }
                }.getOrNull()
            }
            if (text.isNullOrBlank()) toast("Cannot read this file") else importText = text
        }
    }

    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Encrypt every upload", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        VxSwitch(enabled, { on ->
            if (!on) {
                // Turning OFF needs no countdown.
                scope.launch { s.setEncEnabled(false) }
                toast("New uploads are not encrypted. Files uploaded before stay encrypted, so keep your keystore file.")
            } else {
                countdown = 10
                countdownDialog = true
            }
        })
    }
    VxRedWarning("Warning: if the keystore file or its password is lost, encrypted uploads can never be restored.")
    Text(
        "Every file (and every part of a big file) is encrypted on your phone with AES-256 before it goes to Telegram, " +
            "and is uploaded as name.ext.vxenc. File names stay visible in the channel; the content does not. " +
            "The database backup is not encrypted, so it can be imported first on a new phone.",
        style = MaterialTheme.typography.bodySmall
    )
    if (active != null) {
        Text("Active key id: ${active.kid}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "Back up the keystore file now. Without it (and its password) encrypted uploads can never be opened again.",
            style = MaterialTheme.typography.bodySmall
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton({
                runCatching { saveKeystoreCopy(active) }
                    .onSuccess { toast("Saved: ${it.path}") }.onFailure { toast("Cannot save: ${it.message}") }
            }) { Text("Save keystore copy") }
            OutlinedButton({
                runCatching { saveKeystoreCopy(active) }
                    .onSuccess { sendViaOtherApps(ctx, listOf(it)) }.onFailure { toast("Cannot save: ${it.message}") }
            }) { Text("Share keystore") }
        }
    }
    OutlinedButton({ showPicker = true }) { Text("Import keystore (new phone)") }
    Text(
        "On a new phone: import the database first, then import your keystore file here with its password. " +
            "After that, restoring encrypted files decrypts them automatically and saves them as normal files.",
        style = MaterialTheme.typography.bodySmall
    )

    if (countdownDialog) {
        // Locked for the full 10 seconds: back is consumed, outside tap / dismiss does nothing,
        // Cancel is disabled and there is no enable button until the countdown reaches zero.
        BackHandler(enabled = countdown > 0) { /* consume back during the countdown */ }
        LaunchedEffect(countdownDialog) {
            countdown = 10
            while (countdown > 0) {
                delay(1000)
                countdown--
            }
        }
        AlertDialog(
            onDismissRequest = { if (countdown == 0) countdownDialog = false },
            title = { Text("Encrypted upload") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "WARNING: If you lose the keystore file or password, restore will NEVER be possible.",
                        color = Color.Red,
                        fontWeight = FontWeight.ExtraBold,
                        fontStyle = FontStyle.Italic,
                        style = MaterialTheme.typography.titleLarge
                    )
                    if (countdown > 0) {
                        Text(
                            "Read this carefully. You can continue in $countdown s.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        LinearProgressIndicator(
                            progress = { (10 - countdown) / 10f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                if (countdown == 0) {
                    TextButton({
                        countdownDialog = false
                        if (ring.activeKey() == null) createDialog = true
                        else scope.launch { s.setEncEnabled(true); toast("Encrypted upload is on. Keep your keystore file and password safe.") }
                    }) { Text("I understand, turn on") }
                }
            },
            dismissButton = {
                TextButton({ countdownDialog = false }, enabled = countdown == 0) { Text("Cancel") }
            }
        )
    }

    if (createDialog) {
        var p1 by remember { mutableStateOf("") }
        var p2 by remember { mutableStateOf("") }
        var working by remember { mutableStateOf(false) }
        val valid = p1.length >= 8 && p1 == p2
        AlertDialog(
            onDismissRequest = { if (!working) createDialog = false },
            title = { Text("Set a password") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This password locks your keystore file. Write it down: it cannot be recovered.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(p1, { p1 = it }, singleLine = true, label = { Text("Password (8+ characters)") }, visualTransformation = PasswordVisualTransformation())
                    OutlinedTextField(p2, { p2 = it }, singleLine = true, label = { Text("Repeat password") }, visualTransformation = PasswordVisualTransformation(),
                        isError = p2.isNotEmpty() && p1 != p2)
                    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = valid && !working, onClick = {
                    working = true
                    scope.launch {
                        val made = withContext(Dispatchers.IO) {
                            runCatching {
                                val key = VxCrypt.newKey()
                                EncKeyring.Entry(VxCrypt.kidOf(key), key, KeystoreFile.wrap(key, p1.toCharArray()))
                            }
                        }
                        made.onSuccess { e ->
                            s.setEncRing(s.encRing.first().with(e, true))
                            s.setEncEnabled(true)
                            val saved = runCatching { withContext(Dispatchers.IO) { saveKeystoreCopy(e) } }.getOrNull()
                            toast("Encrypted upload is on." + (saved?.let { " Keystore saved: ${it.path}" } ?: " Save the keystore file below."))
                        }.onFailure { toast("Failed: ${it.message}") }
                        working = false; createDialog = false
                    }
                }) { Text("Turn on") }
            },
            dismissButton = { TextButton({ createDialog = false }, enabled = !working) { Text("Cancel") } }
        )
    }

    importText?.let { text ->
        var pw by remember { mutableStateOf("") }
        var working by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!working) importText = null },
            title = { Text("Keystore password") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation())
                    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = pw.isNotEmpty() && !working, onClick = {
                    working = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { KeystoreFile.open(text, pw.toCharArray()) } }
                        r.onSuccess { o ->
                            s.setEncRing(s.encRing.first().with(EncKeyring.Entry(o.kid, o.key, text), true))
                            toast("Keystore imported (key id ${o.kid}). Restored encrypted files will be decrypted automatically.")
                            importText = null
                        }.onFailure { toast(it.message ?: "Cannot open the keystore") }
                        working = false
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton({ importText = null }, enabled = !working) { Text("Cancel") } }
        )
    }
}
