package com.dparadox.vaultx.ui.screens

import com.dparadox.vaultx.ui.components.VxSwitch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import android.widget.Toast
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.ui.components.*
import com.dparadox.vaultx.ui.theme.VxColor
import com.dparadox.vaultx.ui.theme.heroForeground
import com.dparadox.vaultx.ui.theme.VxOverline
import com.dparadox.vaultx.ui.theme.VxSpace
import kotlinx.coroutines.launch

/** Tools tab: groups existing utilities (analyzer, vault, app lock, theme, media, recycle bin, console, help). */
@Composable
fun ToolsScreen(nav: NavController, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val s = remember { (ctx.applicationContext as VaultXApp).sl.settings }
    val scope = rememberCoroutineScope()
    val lock by s.appLock.collectAsState(false)
    val theme by s.theme.collectAsState("system")
    val themeOpts = listOf("system" to "System", "light" to "Light", "dark" to "Dark", "amoled" to "AMOLED")
    val themeIdx = themeOpts.indexOfFirst { it.first == theme }.coerceAtLeast(0)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        VxTopAppBar(onSettings = onOpenSettings)

        Column(Modifier.padding(horizontal = VxSpace.screen), verticalArrangement = Arrangement.spacedBy(VxSpace.md)) {
            val heroFg = heroForeground()
            VxHeroCard {
                Text("STORAGE & UTILITIES", style = VxOverline, color = heroFg.copy(alpha = 0.78f))
                Spacer(Modifier.height(4.dp))
                Text("Keep it clean", style = MaterialTheme.typography.headlineMedium, color = heroFg)
                Text(
                    "Analyze storage, manage encrypted vault and recycle bin",
                    style = MaterialTheme.typography.bodyMedium,
                    color = heroFg.copy(alpha = 0.78f)
                )
                Spacer(Modifier.height(VxSpace.lg))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VxSpace.sm)) {
                    VxHeroSolidButton(
                        text = "Analyze",
                        icon = Icons.Rounded.DonutLarge,
                        onClick = { nav.navigate("analyzer") },
                        modifier = Modifier.weight(1f)
                    )
                    VxHeroGlassButton(
                        text = "Recycle bin",
                        icon = Icons.Rounded.DeleteOutline,
                        onClick = { nav.navigate("trash") },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            VxSectionLabel("All tools")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VxSpace.md)) {
                ToolTile(Icons.Rounded.Dns, VxColor.CatDocs, "FTP server", "Access from network", Modifier.weight(1f)) { nav.navigate("ftp") }
                ToolTile(Icons.Rounded.CloudQueue, VxColor.CatApks, "Google Drive", "Browse & sync", Modifier.weight(1f)) { nav.navigate("drive") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VxSpace.md)) {
                ToolTile(Icons.Rounded.DonutLarge, VxColor.CatVideos, "Storage analyzer", "Find large files", Modifier.weight(1f)) { nav.navigate("analyzer") }
                ToolTile(Icons.Rounded.DeleteOutline, VxColor.CatImages, "Recycle bin", "Restore or clear", Modifier.weight(1f)) { nav.navigate("trash") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VxSpace.md)) {
                ToolTile(Icons.Rounded.CleaningServices, VxColor.CatApks, "Cache cleaner", "All apps · Root / Shizuku", Modifier.weight(1f)) { nav.navigate("cache") }
                ToolTile(Icons.Rounded.Android, VxColor.CatApks, "APK manager", "Apps, extract, install", Modifier.weight(1f)) { nav.navigate("apks") }
            }
            VxRedWarning("Warning: cache cleaning can log out apps that keep their session in cache. APK clone, downgrade, freeze and clear run through Shizuku / Root and can break the target app.")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VxSpace.md)) {
                ToolTile(Icons.Rounded.PictureAsPdf, VxColor.CatDocs, "PDF tools", "Merge, split, images to PDF", Modifier.weight(1f)) { nav.navigate("pdftools") }
                ToolTile(Icons.Rounded.Compress, VxColor.CatVideos, "Media compressor", "Shrink photos and videos", Modifier.weight(1f)) { nav.navigate("compress") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VxSpace.md)) {
                ToolTile(Icons.Rounded.PermMedia, VxColor.CatAudio, "Media library", "Videos, music, photos", Modifier.weight(1f)) { nav.navigate("media") }
                ToolTile(Icons.Rounded.Lock, VxColor.CatFolders, "Encrypted vault", "AES private files", Modifier.weight(1f)) { nav.navigate("vault") }
            }

            VxSectionLabel("SD card / USB storage")
            VxCard {
                val volumes = remember {
                    runCatching { com.dparadox.vaultx.data.files.FileOps.volumes(ctx) }.getOrDefault(emptyList())
                }
                volumes.forEach { v ->
                    Text(
                        "${v.name}: ${com.dparadox.vaultx.data.files.FileOps.formatSize(v.free)} free of " +
                            com.dparadox.vaultx.data.files.FileOps.formatSize(v.total),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (volumes.size <= 1) {
                    Text(
                        "No SD card or USB drive is mounted right now. Connect one and it will show here " +
                            "and in the storage analyzer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(VxSpace.sm))
                VxRedWarning("Warning: formatting erases everything on the SD card / USB drive.")
                Spacer(Modifier.height(VxSpace.sm))
                Text(
                    "Android does not let a normal app format or rename a storage volume - that is " +
                        "reserved for the system Settings app. This opens the system storage settings, " +
                        "where the SD card / USB drive can be formatted or renamed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(VxSpace.md))
                OutlinedButton({
                    if (!com.dparadox.vaultx.data.files.PrivilegedAccess.openSystemStorageSettings(ctx)) {
                        Toast.makeText(ctx, "Could not open system storage settings", Toast.LENGTH_LONG).show()
                    }
                }) {
                    Icon(Icons.Rounded.SdCard, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Format / rename in system settings")
                }
            }

            VxSectionLabel("Security")
            VxCard(padding = VxSpace.xs) {
                VxListRow(
                    icon = Icons.Rounded.Fingerprint,
                    title = "App lock",
                    supporting = if (lock) "On · biometric or device PIN" else "Off",
                    tint = VxColor.CatImages.second,
                    onClick = { scope.launch { s.setAppLock(!lock) } },
                    trailing = { VxSwitch(lock, { v -> scope.launch { s.setAppLock(v) } }) }
                )
            }

            VxSectionLabel("Appearance")
            VxCard {
                Text("Theme", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(VxSpace.sm))
                VxSegmentedPill(
                    options = themeOpts.map { it.second },
                    selectedIndex = themeIdx,
                    onSelect = { i -> scope.launch { s.setTheme(themeOpts[i].first) } }
                )
            }

            VxSectionLabel("More")
            VxCard(padding = VxSpace.xs) {
                VxListRow(Icons.Rounded.Terminal, "Share console", "Live server logs", tint = VxColor.CatDownloads.second, onClick = { nav.navigate("console") })
                VxListRow(Icons.AutoMirrored.Rounded.HelpOutline, "Help & guides", "Set up Telegram and sharing", tint = VxColor.CatAudio.second, onClick = { nav.navigate("help") })
                VxListRow(Icons.Rounded.Tune, "All settings", "Telegram, domain, storage", tint = VxColor.Primary, onClick = onOpenSettings)
            }

            Spacer(Modifier.height(120.dp))
        }
    }
}

@Composable
private fun ToolTile(
    icon: ImageVector,
    colors: Pair<Color, Color>,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    VxCard(modifier = modifier, onClick = onClick, padding = VxSpace.lg) {
        VxBadge(icon = icon, lightColor = colors.first, baseColor = colors.second, size = 46.dp)
        Spacer(Modifier.height(VxSpace.md))
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
