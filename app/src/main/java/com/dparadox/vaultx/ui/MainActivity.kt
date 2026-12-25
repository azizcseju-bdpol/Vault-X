package com.dparadox.vaultx.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import com.dparadox.vaultx.CrashLog
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.ui.screens.PrivacyAgreeScreen
import androidx.compose.ui.graphics.Color
import com.dparadox.vaultx.ui.theme.LiquidGlassBackdrop
import com.dparadox.vaultx.ui.theme.UiStyle
import com.dparadox.vaultx.ui.theme.VaultXTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class MainActivity : AppCompatActivity() {
    private var locked by mutableStateOf(false)
    private var lockEnabled = false
    private var prompting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val sl = (application as VaultXApp).sl
        lockEnabled = runBlocking { sl.settings.appLock.first() }
        locked = lockEnabled
        lifecycleScope.launch { sl.settings.privMode.collect { com.dparadox.vaultx.data.files.PrivilegedAccess.mode = it } }
        lifecycleScope.launch { sl.settings.appLock.collect { lockEnabled = it; if (!it) locked = false } }

        setContent {
            val mode by sl.settings.theme.collectAsState("system")
            val liquidGlass by sl.settings.liquidGlass.collectAsState(true)
            val uiStyle by sl.settings.uiStyle.collectAsState("main")
            val style = UiStyle.fromKey(uiStyle)
            val glassOn = liquidGlass
            VaultXTheme(mode, liquidGlass, style) {
                LiquidGlassBackdrop(enabled = glassOn) {
                Surface(Modifier.fillMaxSize(), color = if (glassOn) Color.Transparent else MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                    val accepted by sl.settings.termsAccepted.collectAsState(null)
                    val scope = rememberCoroutineScope()
                    if (locked) LockScreen { authenticate() } else when (accepted) {
                        null -> {}   // still reading the setting
                        false -> PrivacyAgreeScreen(
                            onAgree = { scope.launch { sl.settings.setTermsAccepted(true) } },
                            onDecline = { finishAffinity() }
                        )
                        else -> {
                            PermissionGate { AppRoot() }
                            CrashReportDialog()
                        }
                    }
                }
                }
            }
        }
    }

    override fun onStop() { super.onStop(); if (lockEnabled) locked = true }
    override fun onResume() { super.onResume(); if (locked && !prompting) authenticate() }

    private fun authenticate() {
        if (prompting) return   // never stack two prompts (onResume + the Unlock button)
        val allowed = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(this, "No screen lock / biometric set up; app lock skipped", Toast.LENGTH_LONG).show()
            locked = false; return
        }
        prompting = true
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { prompting = false; locked = false }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { prompting = false }
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder().setTitle("Unlock Vault X").setAllowedAuthenticators(allowed).build()
        )
    }
}

/** Shown once after a crash: the saved stack trace with a Copy button (see CrashLog). */
@Composable
fun CrashReportDialog() {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var report by remember { mutableStateOf(CrashLog.read(ctx)) }
    val text = report ?: return
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Vault X closed unexpectedly last time") },
        text = {
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                Text("Tap Copy and send this to the developer:", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        },
        confirmButton = {
            TextButton({
                clipboard.setText(AnnotatedString(text))
                Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
            }) { Text("Copy") }
        },
        dismissButton = { TextButton({ CrashLog.clear(ctx); report = null }) { Text("Dismiss") } }
    )
}

@Composable
fun LockScreen(onUnlock: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        com.dparadox.vaultx.ui.components.VxLogoMark(size = 72.dp)
        Spacer(Modifier.height(16.dp))
        Text("Locked", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Text("Vault X is locked", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(20.dp))
        Button(onClick = onUnlock) { Text("Unlock") }
    }
}

private fun hasAccess(ctx: android.content.Context): Boolean =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

@Composable
fun PermissionGate(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    var ok by remember { mutableStateOf(hasAccess(ctx)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) ok = hasAccess(ctx) }
        lifecycle.addObserver(o); onDispose { lifecycle.removeObserver(o) }
    }
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = hasAccess(ctx) }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // MediaStore category queries (Images/Videos/Audio/Recent) return nothing on
    // Android 13+ without READ_MEDIA_* even when all-files access is granted.
    val media = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    LaunchedEffect(ok) {
        if (ok && Build.VERSION.SDK_INT >= 33) {
            val want = arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            ).filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
            if (want.isNotEmpty()) media.launch(want.toTypedArray())
        }
    }
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notif.launch(Manifest.permission.POST_NOTIFICATIONS) }

    if (ok) content() else Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("Vault X needs all-files access", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text("It is a file manager, so it must be able to see your storage.", textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        Button(onClick = {
            if (Build.VERSION.SDK_INT >= 30) {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            } else legacy.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }) { Text("Grant access") }
    }
}
