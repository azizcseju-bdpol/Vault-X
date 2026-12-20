package com.dparadox.vaultx.data.files

import android.content.Context
import com.dparadox.vaultx.security.Crypto
import com.android.apksig.ApkSigner
import com.reandroid.apk.ApkModule
import com.reandroid.archive.writer.ZipAligner
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlAttribute
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Date
import kotlin.coroutines.coroutineContext

/**
 * App clone (package rename + re-sign) and APK signing, MT Manager style.
 * The original app/APK is only read; every output is a new file signed with one
 * persistent VaultX keystore kept in private storage, so clones signed here can
 * be updated in place later. A clone is a different app to Android: it will not
 * pass Play Integrity or the original app's signature checks.
 */
object ApkCloneSign {

    data class Schemes(val v1: Boolean, val v2: Boolean, val v3: Boolean) {
        val label: String get() = listOfNotNull(if (v1) "V1" else null, if (v2) "V2" else null, if (v3) "V3" else null).joinToString("+")
    }

    private val PKG_RE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    fun isValidPackage(name: String): Boolean = name.length in 3..255 && PKG_RE.matches(name)

    /** First free clone package: old.clone1, old.clone2, … skipping installed ones. */
    fun suggestClonePackage(ctx: Context, oldPkg: String): String {
        val pm = ctx.packageManager
        for (i in 1..99) {
            val cand = "$oldPkg.clone$i"
            if (runCatching { pm.getPackageInfo(cand, 0) }.isFailure) return cand
        }
        return "$oldPkg.clone100"
    }

    /** Package name inside an APK file, or null if unreadable. */
    suspend fun packageOf(apk: File): String? = withContext(Dispatchers.IO) {
        runCatching {
            val m = ApkModule.loadApkFile(apk)
            try { m.androidManifest?.packageName } finally { runCatching { m.destroy() } }
        }.getOrNull()
    }

    /**
     * Clones a single (non-split) APK: rewrites the package identity in the binary
     * manifest and resources.arsc, then signs V1+V2+V3 with the VaultX key.
     * Split apps are rejected with a clear message instead of producing a broken APK.
     */
    suspend fun clone(
        ctx: Context, sourceApk: File, split: Boolean, newPackage: String, newLabel: String,
        onProgress: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        require(isValidPackage(newPackage)) { "Invalid package name: $newPackage" }
        require(newLabel.isNotBlank()) { "App name cannot be empty" }
        require(sourceApk.isFile) { "APK file not found" }
        require(!split) { "This app is split into several APKs (App Bundle). Cloning split apps is not supported yet — try a single-APK app." }

        val workDir = File(ctx.cacheDir, "clone-${System.currentTimeMillis()}").apply { mkdirs() }
        val unsigned = File(workDir, "unsigned.apk")
        var module: ApkModule? = null
        try {
            onProgress("Reading APK…")
            coroutineContext.ensureActive()
            val mod = ApkModule.loadApkFile(sourceApk)
            module = mod
            mod.setLoadDefaultFramework(false)
            val manifest = mod.androidManifest ?: error("Cannot read AndroidManifest.xml from this APK")
            val oldPackage = manifest.packageName ?: error("Cannot read package name from this APK")
            require(oldPackage != newPackage) { "New package name is the same as the original" }
            val minSdk = runCatching { manifest.minSdkVersion }.getOrNull()

            onProgress("Changing package name…")
            coroutineContext.ensureActive()
            expandRelativeClassNames(manifest, oldPackage)
            rewriteManifest(manifest, oldPackage, newPackage)
            mod.setPackageName(newPackage)
            rewriteTablePackage(mod, oldPackage, newPackage)
            runCatching { manifest.setApplicationLabel(newLabel) }
            runCatching { manifest.refresh() }

            onProgress("Writing new APK…")
            coroutineContext.ensureActive()
            stripSignatureEntries(mod)
            mod.uncompressedFiles.addPath("resources.arsc")
            runCatching { mod.zipEntryMap.getInputSource("resources.arsc")?.isUncompressed = true }
            val writer = mod.createApkFileWriter(unsigned)
            runCatching { writer.zipAligner?.setFileAlignment(ZipAligner.PREDICATE_NATIVE_LIBS, 16384) }
            writer.write()
            check(unsigned.isFile && unsigned.length() > 0) { "Writing the clone APK failed" }

            onProgress("Signing (V1+V2+V3)…")
            coroutineContext.ensureActive()
            val outDir = ApkManager.backupDir().apply { mkdirs() }
            val out = FileOps.unique(outDir, "${newLabel.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifBlank { "clone" }}_clone.apk")
            signFile(ctx, unsigned, out, Schemes(v1 = true, v2 = true, v3 = true), minSdk)
            out
        } finally {
            runCatching { module?.destroy() }
            workDir.deleteRecursively()
        }
    }

    /** Signs any APK with the chosen scheme combination. Original file is untouched. */
    suspend fun sign(
        ctx: Context, apk: File, schemes: Schemes, onProgress: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        require(apk.isFile) { "APK file not found" }
        require(schemes.v1 || schemes.v2 || schemes.v3) { "Choose at least one signing scheme" }
        onProgress("Signing (${schemes.label})…")
        val dir = apk.parentFile?.takeIf { it.canWrite() } ?: ApkManager.backupDir().apply { mkdirs() }
        val out = FileOps.unique(dir, "${apk.nameWithoutExtension}_signed_${schemes.label.replace("+", "")}.apk")
        try {
            signFile(ctx, apk, out, schemes, null)
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        out
    }

    internal fun signFile(ctx: Context, input: File, output: File, schemes: Schemes, minSdk: Int?) {
        val (privateKey, cert) = signingKey(ctx)
        val signerConfig = ApkSigner.SignerConfig.Builder("vaultx", privateKey, listOf(cert)).build()
        val builder = ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(input)
            .setOutputApk(output)
            .setV1SigningEnabled(schemes.v1)
            .setV2SigningEnabled(schemes.v2)
            .setV3SigningEnabled(schemes.v3)
            .setV4SigningEnabled(false)
            .setCreatedBy("VaultX")
        if (minSdk != null && minSdk > 0) builder.setMinSdkVersion(minSdk)
        builder.build().sign()
        check(output.isFile && output.length() > 0) { "Signing failed, output is empty" }
    }

    // ---- persistent VaultX signing key (private storage, generated once) ----

    private const val ALIAS = "vaultx"

    @Synchronized
    private fun signingKey(ctx: Context): Pair<PrivateKey, X509Certificate> {
        val ksFile = File(ctx.filesDir, "vaultx-signing.p12")
        val prefs = ctx.getSharedPreferences("vaultx_signing", Context.MODE_PRIVATE)
        // HARDENED (fork): keystore password is stored Keystore-encrypted ("enc:" prefix).
        // A plain value from an older version is read once and immediately re-stored encrypted.
        val stored = prefs.getString("pw", null)
        var password: String? = when {
            stored == null -> null
            stored.startsWith("enc:") -> runCatching { Crypto.decryptString(stored.removePrefix("enc:")) }.getOrNull()
            else -> stored.also {
                runCatching { prefs.edit().putString("pw", "enc:" + Crypto.encryptString(it)).apply() }
            }
        }
        if (password == null) {
            val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
            password = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString("pw", "enc:" + Crypto.encryptString(password)).apply()
        }
        if (ksFile.isFile) {
            val ks = KeyStore.getInstance("PKCS12")
            ksFile.inputStream().use { ks.load(it, password.toCharArray()) }
            val key = ks.getKey(ALIAS, password.toCharArray()) as? PrivateKey
            val cert = ks.getCertificate(ALIAS) as? X509Certificate
            if (key != null && cert != null) return key to cert
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val provider = BouncyCastleProvider()
        val name = X500Name("CN=VaultX, O=D.Paradox, C=BD")
        val now = System.currentTimeMillis()
        val cert = JcaX509CertificateConverter().setProvider(provider).getCertificate(
            JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(now), Date(now - 86400000L),
                Date(now + 30L * 365 * 24 * 3600 * 1000), name, kp.public
            ).build(JcaContentSignerBuilder("SHA256withRSA").setProvider(provider).build(kp.private))
        )
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, password.toCharArray())
        ks.setKeyEntry(ALIAS, kp.private, password.toCharArray(), arrayOf<Certificate>(cert))
        val tmp = File(ctx.filesDir, "vaultx-signing.p12.tmp")
        tmp.outputStream().use { ks.store(it, password.toCharArray()) }
        if (!tmp.renameTo(ksFile)) { tmp.copyTo(ksFile, overwrite = true); tmp.delete() }
        return kp.private to cert
    }

    // ---- manifest / resources.arsc rewriting ----

    private const val ID_LABEL = 0x01010001
    private const val ID_NAME = 0x01010003
    private const val ID_PERMISSION = 0x01010006
    private const val ID_READ_PERMISSION = 0x01010007
    private const val ID_WRITE_PERMISSION = 0x01010008
    private const val ID_PERMISSION_GROUP = 0x0101000a
    private const val ID_SHARED_USER_ID = 0x0101000b
    private const val ID_PROCESS = 0x01010011
    private const val ID_TASK_AFFINITY = 0x01010012
    private const val ID_AUTHORITIES = 0x01010018
    private const val ID_TARGET_ACTIVITY = 0x01010202
    private const val ID_SHARED_USER_LABEL = 0x01010261
    private const val ID_BACKUP_AGENT = 0x0101027f
    private const val ID_PARENT_ACTIVITY_NAME = 0x010103a7
    private const val ID_APP_COMPONENT_FACTORY = 0x0101057a
    private const val ID_SHARED_USER_MAX_SDK = 0x0101064d

    private fun matches(attr: ResXmlAttribute, id: Int, name: String): Boolean {
        val attrId = runCatching { attr.nameId }.getOrDefault(0)
        if (attrId != 0) return attrId == id
        return runCatching { attr.name }.getOrNull() == name
    }

    private fun stringValue(attr: ResXmlAttribute): String? =
        if (runCatching { attr.valueType }.getOrNull() == ValueType.STRING)
            runCatching { attr.valueAsString }.getOrNull() else null

    private fun elements(manifest: AndroidManifestBlock): List<ResXmlElement> {
        val out = ArrayList<ResXmlElement>()
        val it = runCatching { manifest.recursiveElements() }.getOrNull() ?: return out
        while (it.hasNext()) runCatching { it.next() }.getOrNull()?.let { out += it }
        return out
    }

    private fun attrs(element: ResXmlElement): List<ResXmlAttribute> {
        val out = ArrayList<ResXmlAttribute>()
        val it = runCatching { element.getAttributes() }.getOrNull() ?: return out
        while (it.hasNext()) runCatching { it.next() }.getOrNull()?.let { out += it }
        return out
    }

    private fun inQueries(element: ResXmlElement): Boolean {
        var cur: ResXmlElement? = runCatching { element.parentElement }.getOrNull()
        while (cur != null) {
            val node: ResXmlElement = cur
            if (runCatching { node.name }.getOrNull() == "queries") return true
            cur = runCatching { node.parentElement }.getOrNull()
        }
        return false
    }

    /** ".MainActivity" must become "old.pkg.MainActivity" before the package changes. */
    private fun expandRelativeClassNames(manifest: AndroidManifestBlock, oldPackage: String) {
        val classElements = setOf("application", "activity", "activity-alias", "service", "receiver", "provider", "instrumentation")
        val classAttrs = listOf(
            ID_NAME to "name", ID_BACKUP_AGENT to "backupAgent",
            ID_APP_COMPONENT_FACTORY to "appComponentFactory",
            ID_PARENT_ACTIVITY_NAME to "parentActivityName",
            ID_TARGET_ACTIVITY to "targetActivity"
        )
        for (element in elements(manifest)) {
            if (runCatching { element.name }.getOrNull() !in classElements) continue
            for (attr in attrs(element)) {
                if (classAttrs.none { (id, n) -> matches(attr, id, n) }) continue
                val v = stringValue(attr)?.trim() ?: continue
                val expanded = when {
                    v.startsWith(".") -> oldPackage + v
                    v.isNotEmpty() && !v.contains('.') && !v.startsWith("@") -> "$oldPackage.$v"
                    else -> null
                }
                if (expanded != null) runCatching { attr.setValueAsString(expanded) }
            }
        }
    }

    private fun renameOwned(value: String, oldPackage: String, newPackage: String): String? = when {
        value == oldPackage -> newPackage
        value.startsWith("$oldPackage.") -> newPackage + value.removePrefix(oldPackage)
        value.startsWith("$oldPackage:") -> newPackage + value.removePrefix(oldPackage)
        else -> null
    }

    private fun rewriteManifest(manifest: AndroidManifestBlock, oldPackage: String, newPackage: String) {
        val declaredPerms = setOf("permission", "permission-tree", "permission-group")
        val usesPerms = setOf("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m")
        val componentPermAttrs = listOf(
            ID_PERMISSION to "permission", ID_READ_PERMISSION to "readPermission",
            ID_WRITE_PERMISSION to "writePermission", ID_PERMISSION_GROUP to "permissionGroup"
        )
        val renamedPerms = HashMap<String, String>()
        val all = elements(manifest)

        // instrumentation points at the original app; a clone must not keep it
        all.filter { runCatching { it.name }.getOrNull() == "instrumentation" }
            .forEach { runCatching { it.removeSelf() } }

        // sharedUserId would clash with the original install
        runCatching { manifest.manifestElement }.getOrNull()?.let { root ->
            attrs(root).filter {
                matches(it, ID_SHARED_USER_ID, "sharedUserId") ||
                    matches(it, ID_SHARED_USER_LABEL, "sharedUserLabel") ||
                    matches(it, ID_SHARED_USER_MAX_SDK, "sharedUserMaxSdkVersion")
            }.forEach { runCatching { root.removeAttribute(it) } }
        }

        // declared custom permissions first, so references can follow the same rename
        for (element in all) {
            if (runCatching { element.name }.getOrNull() !in declaredPerms) continue
            for (attr in attrs(element)) {
                if (!matches(attr, ID_NAME, "name")) continue
                val v = stringValue(attr)?.trim() ?: continue
                val renamed = renameOwned(v, oldPackage, newPackage) ?: "$newPackage.$v"
                renamedPerms[v] = renamed
                runCatching { attr.setValueAsString(renamed) }
            }
        }

        for (element in all) {
            val tag = runCatching { element.name }.getOrNull() ?: continue
            val queries = inQueries(element)
            for (attr in attrs(element)) {
                when {
                    tag == "provider" && !queries && matches(attr, ID_AUTHORITIES, "authorities") -> {
                        val v = stringValue(attr) ?: continue
                        val rewritten = v.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                            .map { auth -> renameOwned(auth, oldPackage, newPackage) ?: "$newPackage.$auth" }
                            .distinct()
                        if (rewritten.isNotEmpty()) runCatching { attr.setValueAsString(rewritten.joinToString(";")) }
                    }
                    matches(attr, ID_PROCESS, "process") -> {
                        val v = stringValue(attr)?.trim() ?: continue
                        if (!v.startsWith(":")) renameOwned(v, oldPackage, newPackage)
                            ?.let { runCatching { attr.setValueAsString(it) } }
                    }
                    matches(attr, ID_TASK_AFFINITY, "taskAffinity") -> {
                        val v = stringValue(attr)?.trim() ?: continue
                        renameOwned(v, oldPackage, newPackage)
                            ?.let { runCatching { attr.setValueAsString(it) } }
                    }
                    (tag in usesPerms && matches(attr, ID_NAME, "name")) ||
                        componentPermAttrs.any { (id, n) -> matches(attr, id, n) } -> {
                        val v = stringValue(attr)?.trim() ?: continue
                        val renamed = renamedPerms[v] ?: renameOwned(v, oldPackage, newPackage)
                        if (renamed != null) runCatching { attr.setValueAsString(renamed) }
                    }
                    tag == "meta-data" && matches(attr, 0x01010024, "value") -> {
                        val v = stringValue(attr) ?: continue
                        if (v.contains(oldPackage)) runCatching {
                            attr.setValueAsString(v.replace(oldPackage, newPackage))
                        }
                    }
                }
            }
        }
    }

    private fun rewriteTablePackage(module: ApkModule, oldPackage: String, newPackage: String) {
        if (!module.hasTableBlock()) return
        val table = runCatching { module.getTableBlock(false) }.getOrNull() ?: return
        var changed = false
        for (pkg in table.listPackages()) {
            val name = runCatching { pkg.name }.getOrNull().orEmpty()
            val renamed = when {
                name == oldPackage -> newPackage
                name.startsWith("$oldPackage.") -> newPackage + name.removePrefix(oldPackage)
                else -> null
            }
            if (renamed != null) { runCatching { pkg.name = renamed }; changed = true }
        }
        if (changed) runCatching { table.refresh() }
    }

    internal fun stripSignatureEntries(module: ApkModule) {
        runCatching { module.apkSignatureBlock = null }
        val archive = module.zipEntryMap
        val signatures = runCatching { archive.listInputSources() }.getOrNull().orEmpty()
            .map { it.name }
            .filter { name ->
                val upper = name.uppercase()
                upper.startsWith("META-INF/") &&
                    (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") ||
                        upper.endsWith(".EC") || upper == "META-INF/MANIFEST.MF")
            }
        signatures.forEach { runCatching { archive.remove(it) } }
    }
}
