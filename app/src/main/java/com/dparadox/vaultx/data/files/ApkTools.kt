package com.dparadox.vaultx.data.files

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/** Full details of an installed app (APK manager → Details). */
data class AppDetails(
    val pkg: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val size: Long,
    val installTime: Long,
    val updateTime: Long,
    val system: Boolean,
    val enabled: Boolean,
    val split: Boolean,
    val minSdk: Int,
    val targetSdk: Int,
    val signatureSha256: String?,
    val permissions: List<Pair<String, Boolean>>,   // name to granted
    val activities: List<String>,
    val services: List<String>,
    val receivers: List<String>,
    val providers: List<String>
)

/** What the compare screen shows for one APK/bundle file. */
data class ApkInspect(
    val file: File,
    val label: String,
    val pkg: String?,
    val versionName: String,
    val versionCode: Long,
    val size: Long,
    val bundle: Boolean,
    val minSdk: Int,
    val targetSdk: Int,
    val signatureSha256: String?,
    val permissions: Set<String>
)


/** What the MT Manager-style APK tap popup shows for one .apk file. */
data class ApkPopupInfo(
    val file: File,
    val label: String,
    val pkg: String?,
    val versionName: String,
    val versionCode: Long,
    val size: Long,
    /** e.g. "V1 + V2 + V3", or "Not signed" / "Unknown". */
    val signatureSchemes: String,
    /** Heuristic only: "No protection detected" or the packer marker found. Never a guarantee. */
    val protection: String,
    val minSdk: Int,
    val targetSdk: Int,
    /** Version name of the same package already installed, if any. */
    val installedVersion: String?
)

/**
 * Privileged APK actions through Shizuku (uid 2000) or Root:
 * install (single + split bundles), batch uninstall, freeze/unfreeze,
 * clear data/cache. Plus read-only app details and APK compare.
 *
 * SELinux note (learned on a real device): system_server cannot read APKs
 * from shared storage, so every APK is staged into /data/local/tmp through
 * the privileged shell before `pm install` / the install-session commands.
 */
object ApkTools {

    private fun versionCodeOf(p: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()

    /** "shizuku" / "root" when a privileged shell can be used right now, else throws with guidance. */
    private fun backend(): String {
        ApkDowngrade.backend()?.let { return it }
        if (PrivilegedAccess.rootAvailable()) return PrivilegedAccess.ROOT
        error(
            "No privileged shell available. Start Shizuku and grant Vault X permission " +
                "(Settings → System file access), or enable Root there, then try again."
        )
    }

    fun backendLabel(): String? = ApkDowngrade.backend()

    private fun trimRaw(raw: String): String {
        val lines = raw.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("at ") && !it.startsWith("... ") }
            .distinct()
        val joined = lines.joinToString("\n")
        return if (joined.length <= 1500) joined else joined.take(1500).trimEnd() + "\n… (output trimmed)"
    }

    private fun friendly(raw: String, what: String): String {
        val r = raw.trim()
        val hint = when {
            r.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") || r.contains("signatures do not match") ->
                "Signature mismatch: this APK is not signed with the same key as the installed app. Uninstall the original first, or clone it instead."
            r.contains("INSTALL_FAILED_VERSION_DOWNGRADE") ->
                "This is an older version than the installed app. Use the Downgrade option instead."
            r.contains("INSTALL_FAILED_MISSING_SPLIT") ->
                "A required split APK is missing from this bundle."
            r.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") -> "Not enough free storage to install."
            r.contains("INSTALL_FAILED_INVALID_APK") || r.contains("INSTALL_PARSE_FAILED") ->
                "This file is not a valid APK for this phone."
            r.contains("INSTALL_FAILED_USER_RESTRICTED") || r.contains("not allowed") ->
                "The action was blocked by the system or a device policy."
            r.contains("avc:") || r.contains("Unable to open file") || r.contains("Can't open file") ->
                "Android could not read the APK file (SELinux). Vault X stages APKs in /data/local/tmp; check free space and try again."
            else -> "$what failed. Details from Android are below."
        }
        return listOfNotNull(hint, trimRaw(r).ifBlank { null }).joinToString("\n\n")
    }

    /** Copies [files] into /data/local/tmp via the privileged shell; returns staged paths. Caller cleans up. */
    private fun stage(runMode: String, files: List<File>, tag: String): List<String> {
        val stamp = System.currentTimeMillis()
        val staged = ArrayList<String>()
        try {
            files.forEachIndexed { i, f ->
                val tmp = "/data/local/tmp/vaultx_${tag}_${stamp}_$i.apk"
                PrivilegedAccess.execAs(
                    runMode,
                    "cp ${PrivilegedAccess.quote(f.path)} ${PrivilegedAccess.quote(tmp)}" +
                        " && chmod 644 ${PrivilegedAccess.quote(tmp)}",
                    timeoutMs = 120_000L
                )
                staged += tmp
            }
        } catch (e: Exception) {
            cleanup(runMode, staged)
            error(
                "Could not stage the APK in /data/local/tmp (needed so Android can read it). " +
                    "Check free space and that Shizuku/Root is still running.\n\n" + trimRaw(e.message ?: "")
            )
        }
        return staged
    }

    private fun cleanup(runMode: String, staged: List<String>) {
        if (staged.isEmpty()) return
        runCatching {
            PrivilegedAccess.execAs(
                runMode,
                "rm -f " + staged.joinToString(" ") { PrivilegedAccess.quote(it) },
                timeoutMs = 30_000L
            )
        }
    }

    /** If [f] is outside shared storage the shell may not read it; copy it to Download/VaultX_APKs first. */
    private fun readableSource(f: File): Pair<File, File?> {
        val shared = f.path.startsWith("/storage/emulated/") || f.path.startsWith("/sdcard/") ||
            f.path.startsWith("/data/local/tmp/")
        if (shared) return f to null
        val dir = ApkManager.backupDir().apply { mkdirs() }
        val tmp = File(dir, "vaultx-install-tmp-${System.currentTimeMillis()}.${f.extension.ifBlank { "apk" }}")
        f.inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        return tmp to tmp
    }

    /** Install one APK through Shizuku/Root (`pm install -r`, staged). [downgrade] adds `-d`. */
    suspend fun installSingle(file: File, downgrade: Boolean = false, onProgress: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            require(file.isFile) { "APK file not found: ${file.path}" }
            onProgress("Checking Shizuku / Root…")
            val runMode = backend()
            val (source, tempCopy) = readableSource(file)
            var staged: List<String> = emptyList()
            try {
                onProgress("Staging APK…")
                staged = stage(runMode, listOf(source), "install")
                onProgress(if (runMode == PrivilegedAccess.SHIZUKU) "Installing via Shizuku…" else "Installing via Root…")
                val flags = if (downgrade) "-d -r" else "-r"
                val out = try {
                    PrivilegedAccess.execAs(
                        runMode,
                        "pm install $flags --user 0 ${PrivilegedAccess.quote(staged.first())}",
                        timeoutMs = 300_000L
                    )
                } catch (e: Exception) {
                    error(friendly(e.message ?: "Install failed", "Install"))
                }
                if (!out.contains("Success", ignoreCase = true)) error(friendly(out, "Install"))
                "Installed ${file.name} via ${if (runMode == PrivilegedAccess.SHIZUKU) "Shizuku" else "Root"}."
            } finally {
                cleanup(runMode, staged)
                tempCopy?.let { runCatching { it.delete() } }
            }
        }

    private val ARCH_TOKENS = listOf(
        "arm64_v8a" to "arm64-v8a", "arm64-v8a" to "arm64-v8a",
        "armeabi_v7a" to "armeabi-v7a", "armeabi-v7a" to "armeabi-v7a",
        "x86_64" to "x86_64", "x86" to "x86"
    )

    private fun archOf(name: String): String? {
        val n = name.lowercase()
        return ARCH_TOKENS.sortedByDescending { it.first.length }
            .firstOrNull { n.contains(it.first) }?.second
    }

    /**
     * Install a split bundle (.apks/.apkm/.xapk) directly through an
     * install session (`pm install-create` / `install-write` /
     * `install-commit`). `pm install-multiple` is NOT used: some ROMs
     * (seen on Realme) reject it with "Unknown command: install-multiple",
     * while the session commands are supported everywhere.
     * Other-CPU splits are skipped; .obb files are
     * reported, not installed. Throws with a readable message on failure —
     * the UI then offers Merge + Install as the fallback.
     */
    suspend fun installBundle(ctx: Context, bundle: File, onProgress: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            require(bundle.isFile) { "Bundle file not found" }
            require(ApkSplitMerge.isBundle(bundle)) { "Not a split-APK bundle (.apks/.apkm/.xapk)" }
            onProgress("Checking Shizuku / Root…")
            val runMode = backend()
            val workDir = File(ctx.cacheDir, "split-install-${System.currentTimeMillis()}").apply { mkdirs() }
            var staged: List<String> = emptyList()
            try {
                onProgress("Reading bundle…")
                val deviceAbis = Build.SUPPORTED_ABIS.toList()
                val skipped = ArrayList<String>()
                var obbCount = 0
                val parts = ArrayList<File>()
                ZipFile(bundle).use { zip ->
                    val entries = zip.entries().toList().filter { !it.isDirectory }
                    obbCount = entries.count { it.name.lowercase().endsWith(".obb") }
                    val apkEntries = entries.filter { it.name.lowercase().endsWith(".apk") }
                    require(apkEntries.isNotEmpty()) {
                        "No APK files inside this bundle. It may be damaged or not a real .${bundle.extension.lowercase()} file."
                    }
                    for (entry in apkEntries) {
                        coroutineContext.ensureActive()
                        val name = File(entry.name).name
                        if (name.isBlank()) continue
                        val arch = archOf(name)
                        if (arch != null && arch !in deviceAbis) {
                            skipped += "$name (other CPU: $arch)"
                            continue
                        }
                        val out = FileOps.unique(workDir, name)
                        zip.getInputStream(entry).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                        parts += out
                    }
                }
                require(parts.isNotEmpty()) { "No APK for this device's CPU (${deviceAbis.joinToString()}) inside the bundle." }
                // base/master first, so the session gets the base APK before its splits
                val ordered = parts.sortedBy {
                    val n = it.name.lowercase()
                    if (n == "base.apk" || n == "master.apk" || !n.startsWith("split")) 0 else 1
                }
                // staged files must be readable by the shell: move parts to Download first if cache is private
                val readable = ordered.map { readableSource(it) }
                try {
                    onProgress("Staging ${ordered.size} APKs…")
                    staged = stage(runMode, readable.map { it.first }, "split")
                    onProgress(
                        if (runMode == PrivilegedAccess.SHIZUKU) "Installing splits via Shizuku…"
                        else "Installing splits via Root…"
                    )
                    // Install-session flow (install-multiple is missing on some ROMs):
                    // create -> write each staged APK -> commit; abandon on failure.
                    var session: String? = null
                    val out = try {
                        onProgress("Creating install session…")
                        val created = PrivilegedAccess.execAs(
                            runMode, "pm install-create -r --user 0", timeoutMs = 60_000L
                        )
                        session = Regex("""\[(\d+)]""").find(created)?.groupValues?.get(1)
                            ?: error("Could not create an install session.\n\n" + trimRaw(created))
                        ordered.forEachIndexed { i, part ->
                            onProgress("Writing ${part.name} (${i + 1}/${ordered.size})…")
                            val size = readable[i].first.length()
                            val wrote = PrivilegedAccess.execAs(
                                runMode,
                                "pm install-write -S $size $session " +
                                    PrivilegedAccess.quote(part.name) + " " +
                                    PrivilegedAccess.quote(staged[i]),
                                timeoutMs = 300_000L
                            )
                            if (!wrote.contains("Success", ignoreCase = true)) {
                                error("Writing ${part.name} into the install session failed.\n\n" + trimRaw(wrote))
                            }
                        }
                        onProgress("Committing install…")
                        PrivilegedAccess.execAs(
                            runMode, "pm install-commit $session", timeoutMs = 300_000L
                        )
                    } catch (e: Exception) {
                        session?.let { sid ->
                            runCatching {
                                PrivilegedAccess.execAs(runMode, "pm install-abandon $sid", timeoutMs = 30_000L)
                            }
                        }
                        error(friendly(e.message ?: "Split install failed", "Split install"))
                    }
                    if (!out.contains("Success", ignoreCase = true)) {
                        session?.let { sid ->
                            runCatching {
                                PrivilegedAccess.execAs(runMode, "pm install-abandon $sid", timeoutMs = 30_000L)
                            }
                        }
                        error(friendly(out, "Split install"))
                    }
                    buildString {
                        append("Installed ${bundle.name} (${ordered.size} APKs) via ")
                        append(if (runMode == PrivilegedAccess.SHIZUKU) "Shizuku" else "Root")
                        append(".")
                        if (skipped.isNotEmpty()) append("\nSkipped: ${skipped.joinToString()}")
                        if (obbCount > 0) append("\nNote: $obbCount .obb file(s) in the bundle were not installed; the app may need them separately.")
                    }
                } finally {
                    readable.forEach { it.second?.let { t -> runCatching { t.delete() } } }
                }
            } finally {
                cleanup(runMode, staged)
                workDir.deleteRecursively()
            }
        }

    /** Uninstall several apps through the shell. Returns a per-app result summary. */
    suspend fun uninstallMany(apps: List<InstalledApp>, onProgress: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            require(apps.isNotEmpty()) { "No apps selected" }
            val runMode = backend()
            val ok = ArrayList<String>()
            val failed = ArrayList<String>()
            apps.forEachIndexed { i, app ->
                coroutineContext.ensureActive()
                onProgress("Uninstalling ${app.label} (${i + 1}/${apps.size})…")
                val out = runCatching {
                    PrivilegedAccess.execAs(
                        runMode,
                        "pm uninstall --user 0 ${PrivilegedAccess.quote(app.pkg)}",
                        timeoutMs = 120_000L
                    )
                }
                if (out.isSuccess && out.getOrThrow().contains("Success", ignoreCase = true)) ok += app.label
                else failed += "${app.label}: ${trimRaw(out.exceptionOrNull()?.message ?: out.getOrNull() ?: "failed").lineSequence().firstOrNull() ?: "failed"}"
            }
            buildString {
                if (ok.isNotEmpty()) append("Uninstalled ${ok.size}: ${ok.joinToString()}")
                if (failed.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    append("Failed ${failed.size}:\n${failed.joinToString("\n")}")
                }
            }
        }

    /** Freeze (disable-user) or unfreeze (enable) an app. Data is kept either way. */
    suspend fun setFrozen(app: InstalledApp, freeze: Boolean, onProgress: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            val runMode = backend()
            onProgress(if (freeze) "Freezing ${app.label}…" else "Unfreezing ${app.label}…")
            val cmd = if (freeze) "pm disable-user --user 0 ${PrivilegedAccess.quote(app.pkg)}"
                      else "pm enable ${PrivilegedAccess.quote(app.pkg)}"
            try {
                PrivilegedAccess.execAs(runMode, cmd, timeoutMs = 60_000L)
            } catch (e: Exception) {
                error(friendly(e.message ?: "Failed", if (freeze) "Freeze" else "Unfreeze"))
            }
            if (freeze) "${app.label} is frozen. It stays installed with its data, but cannot run until unfrozen."
            else "${app.label} is unfrozen and can run again."
        }

    /** Clear an app's data (`pm clear`) or only its cache (`pm clear --cache-only`, Android 14+). */
    suspend fun clearApp(app: InstalledApp, cacheOnly: Boolean, onProgress: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            val runMode = backend()
            onProgress(if (cacheOnly) "Clearing cache of ${app.label}…" else "Clearing data of ${app.label}…")
            val cmd = if (cacheOnly) "pm clear --cache-only ${PrivilegedAccess.quote(app.pkg)}"
                      else "pm clear ${PrivilegedAccess.quote(app.pkg)}"
            val out = try {
                PrivilegedAccess.execAs(runMode, cmd, timeoutMs = 60_000L)
            } catch (e: Exception) {
                if (cacheOnly) error(
                    "Clearing only the cache is not supported by this Android version's shell. " +
                        "Use Clear data, or the system App info screen.\n\n" + trimRaw(e.message ?: "")
                )
                error(friendly(e.message ?: "Failed", "Clear data"))
            }
            if (!out.contains("Success", ignoreCase = true)) {
                if (cacheOnly) error("Cache clear was refused. Use the system App info screen instead.\n\n" + trimRaw(out))
                error(friendly(out, "Clear data"))
            }
            if (cacheOnly) "Cache cleared for ${app.label}." else "Data cleared for ${app.label}. It will start like a fresh install."
        }

    private fun signatureSha256(p: PackageInfo): String? = runCatching {
        val cert: ByteArray? = if (Build.VERSION.SDK_INT >= 28) {
            p.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else @Suppress("DEPRECATION") p.signatures?.firstOrNull()?.toByteArray()
        cert?.let {
            MessageDigest.getInstance("SHA-256").digest(it)
                .joinToString(":") { b -> "%02X".format(b) }
        }
    }.getOrNull()

    private fun detailFlags(): Int {
        var f = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        f = f or (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
                else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES)
        return f
    }

    /** Full details of an installed app; null when it is not installed. */
    suspend fun appDetails(ctx: Context, pkg: String): AppDetails? = withContext(Dispatchers.IO) {
        val pm = ctx.packageManager
        val p = runCatching {
            if (Build.VERSION.SDK_INT >= 33)
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(detailFlags().toLong()))
            else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, detailFlags())
        }.getOrNull() ?: return@withContext null
        val ai = p.applicationInfo
        val paths = listOfNotNull(ai?.sourceDir) + (ai?.splitSourceDirs?.toList().orEmpty())
        val perms = p.requestedPermissions?.mapIndexed { i, name ->
            val granted = p.requestedPermissionsFlags?.getOrNull(i)
                ?.let { it and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 } ?: false
            name to granted
        }.orEmpty().sortedBy { it.first }
        AppDetails(
            pkg = p.packageName,
            label = ai?.let { runCatching { it.loadLabel(pm).toString() }.getOrNull() } ?: p.packageName,
            versionName = p.versionName.orEmpty(),
            versionCode = versionCodeOf(p),
            size = paths.sumOf { File(it).length() },
            installTime = p.firstInstallTime,
            updateTime = p.lastUpdateTime,
            system = ai != null && (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0,
            enabled = ai?.enabled ?: true,
            split = paths.size > 1,
            minSdk = ai?.minSdkVersion ?: 0,
            targetSdk = ai?.targetSdkVersion ?: 0,
            signatureSha256 = signatureSha256(p),
            permissions = perms,
            activities = p.activities?.map { it.name }.orEmpty().sorted(),
            services = p.services?.map { it.name }.orEmpty().sorted(),
            receivers = p.receivers?.map { it.name }.orEmpty().sorted(),
            providers = p.providers?.map { it.name }.orEmpty().sorted()
        )
    }

    /** Inspect one APK/bundle file for the compare screen and the installer. */
    suspend fun inspectFile(ctx: Context, file: File): ApkInspect = withContext(Dispatchers.IO) {
        val pm = ctx.packageManager
        val bundle = ApkSplitMerge.isBundle(file)
        val target: File? = if (bundle) ApkManager.extractBaseApk(ctx, file) else file
        try {
            val p = target?.let {
                runCatching {
                    if (Build.VERSION.SDK_INT >= 33)
                        pm.getPackageArchiveInfo(it.path, PackageManager.PackageInfoFlags.of(detailFlags().toLong()))
                    else @Suppress("DEPRECATION") pm.getPackageArchiveInfo(it.path, detailFlags())
                }.getOrNull()
            }
            p?.applicationInfo?.let { ai ->
                val src = target?.path
                if (src != null) { ai.sourceDir = src; ai.publicSourceDir = src }
            }
            ApkInspect(
                file = file,
                label = p?.applicationInfo?.let { runCatching { it.loadLabel(pm).toString() }.getOrNull() }
                    ?: file.nameWithoutExtension,
                pkg = p?.packageName,
                versionName = p?.versionName.orEmpty(),
                versionCode = p?.let { versionCodeOf(it) } ?: 0L,
                size = file.length(),
                bundle = bundle,
                minSdk = p?.applicationInfo?.minSdkVersion ?: 0,
                targetSdk = p?.applicationInfo?.targetSdkVersion ?: 0,
                signatureSha256 = p?.let { signatureSha256(it) },
                permissions = p?.requestedPermissions?.toSet().orEmpty()
            )
        } finally {
            if (bundle) target?.delete()
        }
    }

    // ---- APK tap popup info (signature schemes + protection heuristic) ----

    /**
     * Signature schemes present in [apk], read directly from the file:
     * V1 = JAR signing entries under META-INF, V2/V3/V3.1 = block IDs in the
     * APK Signing Block. This only reports which schemes are present; it does
     * not cryptographically verify them (Android does that at install time).
     */
    fun signatureSchemes(apk: File): String {
        var v1 = false
        runCatching {
            ZipFile(apk).use { zip ->
                val names = zip.entries().toList().map { it.name.uppercase() }
                v1 = names.any { it == "META-INF/MANIFEST.MF" } &&
                    names.any { it.startsWith("META-INF/") && (it.endsWith(".RSA") || it.endsWith(".DSA") || it.endsWith(".EC")) }
            }
        }
        var v2 = false; var v3 = false; var v31 = false
        runCatching {
            RandomAccessFile(apk, "r").use { raf ->
                val len = raf.length()
                if (len < 32) return@runCatching
                // Footer: signing-block size (8 bytes LE) + magic "APK Sig Block 42" (16 bytes),
                // sitting immediately before the ZIP End Of Central Directory record. The EOCD is
                // not always at len-22 (ZIP comment), so scan back for the magic instead.
                val magic = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
                val scan = minOf(len, 66000L).toInt()
                val tail = ByteArray(scan)
                raf.seek(len - scan); raf.readFully(tail)
                var magicAt = -1
                for (i in tail.size - magic.size downTo 0) {
                    if (magic.indices.all { tail[i + it] == magic[it] }) { magicAt = i; break }
                }
                if (magicAt < 8) return@runCatching
                fun le64(off: Int): Long { var v = 0L; for (i in 7 downTo 0) v = (v shl 8) or (tail[off + i].toLong() and 0xFF); return v }
                val blockSize = le64(magicAt - 8)
                val footerAbs = (len - scan) + magicAt - 8   // absolute offset of the trailing size field
                val blockStart = footerAbs - blockSize
                if (blockSize <= 24 || blockStart < 0) return@runCatching
                // Pairs between the leading size field and the trailing size field:
                // each pair is length (8 LE, includes the 4-byte ID) + ID (4 LE) + value.
                var pos = blockStart + 8
                val end = footerAbs
                val buf = ByteArray(12)
                while (pos + 12 <= end) {
                    raf.seek(pos); raf.readFully(buf)
                    var pairLen = 0L; for (i in 7 downTo 0) pairLen = (pairLen shl 8) or (buf[i].toLong() and 0xFF)
                    var id = 0; for (i in 11 downTo 8) id = (id shl 8) or (buf[i].toInt() and 0xFF)
                    when (id) {
                        0x7109871a -> v2 = true
                        0xf05368c0.toInt() -> v3 = true
                        0x1b93ad61 -> v31 = true
                    }
                    if (pairLen < 4) break
                    pos += 8 + pairLen
                }
            }
        }
        val parts = listOfNotNull(
            if (v1) "V1" else null, if (v2) "V2" else null,
            if (v3) "V3" else null, if (v31) "V3.1" else null
        )
        return if (parts.isEmpty()) "Not signed" else parts.joinToString(" + ")
    }

    // Native library / asset markers of well-known APK packers (protectors).
    private val PACKER_MARKERS = listOf(
        "libjiagu" to "360 Jiagu", "libsecexe" to "Bangcle", "libsecmain" to "Bangcle",
        "libdexhelper" to "DexProtector", "libshell" to "Tencent Legu",
        "libtup" to "Tencent", "libexecmain" to "Ijiami", "libijm" to "Ijiami",
        "libchaosvmp" to "Naga", "libvdog" to "Virbox", "libnesec" to "NetEase YiDun",
        "libnqshield" to "NQ Shield", "libapkprotect" to "APKProtect",
        "libddog" to "Virbox", "libprotect" to "Unknown packer"
    )

    /** Heuristic packer check from entry names only; absence of a marker is not proof of no protection. */
    fun protectionOf(apk: File): String = runCatching {
        ZipFile(apk).use { zip ->
            val names = zip.entries().toList().map { it.name.lowercase() }
            for ((marker, label) in PACKER_MARKERS) {
                if (names.any { it.contains(marker) }) return@use "Protected ($label)"
            }
            "No protection detected"
        }
    }.getOrDefault("Unknown")

    /** Info for the APK tap popup: archive info + schemes + protection + installed version. */
    suspend fun popupInfo(ctx: Context, file: File): ApkPopupInfo = withContext(Dispatchers.IO) {
        val pm = ctx.packageManager
        val p = runCatching {
            if (Build.VERSION.SDK_INT >= 33)
                pm.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(0L))
            else @Suppress("DEPRECATION") pm.getPackageArchiveInfo(file.path, 0)
        }.getOrNull()
        p?.applicationInfo?.let { it.sourceDir = file.path; it.publicSourceDir = file.path }
        val pkg = p?.packageName
        ApkPopupInfo(
            file = file,
            label = p?.applicationInfo?.let { runCatching { it.loadLabel(pm).toString() }.getOrNull() }
                ?: file.nameWithoutExtension,
            pkg = pkg,
            versionName = p?.versionName.orEmpty(),
            versionCode = p?.let { versionCodeOf(it) } ?: 0L,
            size = file.length(),
            signatureSchemes = signatureSchemes(file),
            protection = protectionOf(file),
            minSdk = p?.applicationInfo?.minSdkVersion ?: 0,
            targetSdk = p?.applicationInfo?.targetSdkVersion ?: 0,
            installedVersion = pkg?.let {
                runCatching {
                    if (Build.VERSION.SDK_INT >= 33)
                        pm.getPackageInfo(it, PackageManager.PackageInfoFlags.of(0L)).versionName
                    else @Suppress("DEPRECATION") pm.getPackageInfo(it, 0).versionName
                }.getOrNull()
            }
        )
    }
}
