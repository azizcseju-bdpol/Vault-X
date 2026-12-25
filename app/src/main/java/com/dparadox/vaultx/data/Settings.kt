package com.dparadox.vaultx.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.dparadox.vaultx.security.Crypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.vxStore by preferencesDataStore("vaultx_settings")

class Settings(private val ctx: Context) {
    private object K {
        val tgToken = stringPreferencesKey("tg_token")
        val tgChat = stringPreferencesKey("tg_chat")
        val tgMode = stringPreferencesKey("tg_mode")
        val tgChatName = stringPreferencesKey("tg_chat_name")
        val tdId = stringPreferencesKey("td_api_id")
        val tdHash = stringPreferencesKey("td_api_hash")
        val tgBase = stringPreferencesKey("tg_base")
        val trashDays = intPreferencesKey("trash_days")
        val wifiOnly = booleanPreferencesKey("wifi_only")
        val charging = booleanPreferencesKey("charging_only")
        val backupOn = booleanPreferencesKey("backup_on")
        val backupInt = stringPreferencesKey("backup_interval")
        val folders = stringSetPreferencesKey("backup_folders")
        val folderMap = stringPreferencesKey("backup_folder_map")
        val targetsSeeded = booleanPreferencesKey("backup_targets_seeded")
        val theme = stringPreferencesKey("theme")
        val liquidGlass = booleanPreferencesKey("liquid_glass")
        val uiStyle = stringPreferencesKey("ui_style")
        val privMode = stringPreferencesKey("priv_mode")
        val lock = booleanPreferencesKey("app_lock")
        val cfPath = stringPreferencesKey("cf_path")
        val shortcuts = stringSetPreferencesKey("custom_shortcuts")
        val terms = booleanPreferencesKey("terms_accepted")
        val dbAutoOn = booleanPreferencesKey("db_auto_on")
        val dbAutoInt = stringPreferencesKey("db_auto_interval")
        val dbLastMsg = stringPreferencesKey("db_last_msg")
        val uploadDelay = stringPreferencesKey("upload_delay")
        val tunnelProto = stringPreferencesKey("tunnel_protocol")
        val splitSize = stringPreferencesKey("split_size")
        val streamWifi = booleanPreferencesKey("stream_wifi")
        val updAuto = booleanPreferencesKey("update_auto_check")
        val updLast = longPreferencesKey("update_last_check")
        val updDismissed = stringPreferencesKey("update_dismissed_tag")
        val cfDomain = stringPreferencesKey("cf_domain")
        val cfTunnelToken = stringPreferencesKey("cf_tunnel_token")
        val cfApiToken = stringPreferencesKey("cf_api_token")
        val ftpPort = intPreferencesKey("ftp_port")
        val ftpUser = stringPreferencesKey("ftp_user")
        val ftpPass = stringPreferencesKey("ftp_pass")
        val ftpRandom = booleanPreferencesKey("ftp_random")
        val ftpHidden = booleanPreferencesKey("ftp_hidden")
        val ftpReadOnly = booleanPreferencesKey("ftp_readonly")
        val gdClientId = stringPreferencesKey("gd_client_id")
        val gdSecret = stringPreferencesKey("gd_client_secret")
        val gdRefresh = stringPreferencesKey("gd_refresh")
        val gdAccess = stringPreferencesKey("gd_access")
        val gdExpiry = longPreferencesKey("gd_expiry")
        val gdEmail = stringPreferencesKey("gd_email")
        val gdAccounts = stringPreferencesKey("gd_accounts")
        val gdActive = stringPreferencesKey("gd_active")
        val encOn = booleanPreferencesKey("enc_upload_on")
        val encRing = stringPreferencesKey("enc_keyring")
    }

    private fun <T> f(k: Preferences.Key<T>, d: T): Flow<T> = ctx.vxStore.data.map { it[k] ?: d }
    private suspend fun <T> p(k: Preferences.Key<T>, v: T) { ctx.vxStore.edit { it[k] = v } }

    /** Bot token is stored encrypted with a Keystore key. */
    val tgToken: Flow<String> = ctx.vxStore.data.map { pr ->
        pr[K.tgToken]?.let { runCatching { Crypto.decryptString(it) }.getOrDefault("") } ?: ""
    }
    suspend fun setTgToken(v: String) = p(K.tgToken, if (v.isBlank()) "" else Crypto.encryptString(v.trim()))

    val tgMode = f(K.tgMode, "bot");                    suspend fun setTgMode(v: String) = p(K.tgMode, v)
    val tdApiId = f(K.tdId, "");                        suspend fun setTdApiId(v: String) = p(K.tdId, v.trim())
    val tdApiHash: Flow<String> = ctx.vxStore.data.map { pr ->
        pr[K.tdHash]?.let { runCatching { Crypto.decryptString(it) }.getOrDefault("") } ?: ""
    }
    suspend fun setTdApiHash(v: String) = p(K.tdHash, if (v.isBlank()) "" else Crypto.encryptString(v.trim()))
    val tgChatName = f(K.tgChatName, "");               suspend fun setTgChatName(v: String) = p(K.tgChatName, v)
    val tgChat = f(K.tgChat, "");                       suspend fun setTgChat(v: String) = p(K.tgChat, v.trim())
    val tgBase = f(K.tgBase, "https://api.telegram.org")
    /** HARDENED (fork): custom Bot API base must be https, otherwise the bot token would travel in cleartext. */
    suspend fun setTgBase(v: String) {
        val t = v.trim().trimEnd('/')
        p(K.tgBase, if (t.startsWith("https://", ignoreCase = true)) t else "https://api.telegram.org")
    }
    val trashDays = f(K.trashDays, 30);                 suspend fun setTrashDays(v: Int) = p(K.trashDays, v)
    val wifiOnly = f(K.wifiOnly, true);                 suspend fun setWifiOnly(v: Boolean) = p(K.wifiOnly, v)
    val chargingOnly = f(K.charging, false);            suspend fun setChargingOnly(v: Boolean) = p(K.charging, v)
    val backupEnabled = f(K.backupOn, false);           suspend fun setBackupEnabled(v: Boolean) = p(K.backupOn, v)
    val backupInterval = f(K.backupInt, "daily");       suspend fun setBackupInterval(v: String) = p(K.backupInt, v)
    /** Old single list of backup folders. Still used as the folder list of a channel until that channel gets its own list. */
    val backupFolders = f(K.folders, emptySet<String>()); suspend fun setBackupFolders(v: Set<String>) = p(K.folders, v)
    /** Backup folders per channel: chat key -> folders. Each folder is backed up to its own channel. */
    val backupFolderMap: Flow<Map<String, Set<String>>> = ctx.vxStore.data.map { parseFolderMap(it[K.folderMap]) }
    suspend fun setBackupFoldersFor(chat: String, folders: Set<String>) {
        ctx.vxStore.edit { pr ->
            val m = parseFolderMap(pr[K.folderMap]).toMutableMap()
            m[chatKey(chat)] = folders
            pr[K.folderMap] = folderMapJson(m)
        }
    }
    /** Channels and their folders were copied from the old settings into the upload database (done once). */
    val targetsSeeded = f(K.targetsSeeded, false);      suspend fun setTargetsSeeded(v: Boolean) = p(K.targetsSeeded, v)
    val theme = f(K.theme, "system");                   suspend fun setTheme(v: String) = p(K.theme, v)
    val liquidGlass = f(K.liquidGlass, true);           suspend fun setLiquidGlass(v: Boolean) = p(K.liquidGlass, v)
    /** Whole-app UI style key ("main", "purple_dark", ...). */
    val uiStyle = f(K.uiStyle, "main");                suspend fun setUiStyle(v: String) = p(K.uiStyle, v)
    /** System file access for Android/data & Android/obb: "off", "root" or "shizuku". */
    val privMode = f(K.privMode, "off");                suspend fun setPrivMode(v: String) = p(K.privMode, v)
    val appLock = f(K.lock, false);                     suspend fun setAppLock(v: Boolean) = p(K.lock, v)
    /** Custom Files shortcuts, each encoded as "createdAt|type|value|label" (type = dir or ext). */
    val shortcuts = f(K.shortcuts, emptySet<String>());   suspend fun setShortcuts(v: Set<String>) = p(K.shortcuts, v)
    /** Encrypted upload: every uploaded file is encrypted with the active key first. */
    val encEnabled = f(K.encOn, false);                 suspend fun setEncEnabled(v: Boolean) = p(K.encOn, v)
    /** Keys for encrypted upload, stored encrypted with the Android Keystore (never in plain text). */
    val encRing: Flow<com.dparadox.vaultx.security.EncKeyring> = ctx.vxStore.data.map { pr ->
        com.dparadox.vaultx.security.EncKeyring.fromJson(pr[K.encRing]?.let { runCatching { Crypto.decryptString(it) }.getOrNull() })
    }
    suspend fun setEncRing(r: com.dparadox.vaultx.security.EncKeyring) = p(K.encRing, Crypto.encryptString(r.toJson()))
    val cfPath = f(K.cfPath, "");                       suspend fun setCfPath(v: String) = p(K.cfPath, v.trim())
    /** Privacy policy + terms accepted on first launch. */
    val termsAccepted = f(K.terms, false);              suspend fun setTermsAccepted(v: Boolean) = p(K.terms, v)
    /** Upload the upload-database backup to Telegram automatically (interval like "10m", "6h", "8d", or daily/weekly/monthly). */
    val dbAutoEnabled = f(K.dbAutoOn, false);           suspend fun setDbAutoEnabled(v: Boolean) = p(K.dbAutoOn, v)
    val dbAutoInterval = f(K.dbAutoInt, "daily");       suspend fun setDbAutoInterval(v: String) = p(K.dbAutoInt, v)
    /** "chatId|messageId" of the last pinned database backup, so the next one can replace its pin. */
    val dbLastMsg = f(K.dbLastMsg, "");                 suspend fun setDbLastMsg(v: String) = p(K.dbLastMsg, v)

    /**
     * Pause between two Telegram uploads (flood-wait protection): "off", "3s", "5s", "40s", "5m", "1h" ...
     * Default is "5s": a fresh install / first Telegram connect starts with 5s selected. The default only
     * applies while the key was never written, so a user who explicitly picked a value (including "off")
     * keeps that value; changing it later in Settings writes the key and wins over this default.
     */
    val uploadDelay = f(K.uploadDelay, "5s");          suspend fun setUploadDelay(v: String) = p(K.uploadDelay, v.trim().lowercase())

    /** Part size for big files: "auto" (the largest a message can carry), or e.g. "100mb", "500mb", "1gb". */
    val splitSize = f(K.splitSize, "auto");             suspend fun setSplitSize(v: String) = p(K.splitSize, v.trim().lowercase())

    /** Stream links can be opened by other devices on the same Wi-Fi (off = only this phone). */
    val streamWifi = f(K.streamWifi, true);             suspend fun setStreamWifi(v: Boolean) = p(K.streamWifi, v)

    // ---- app updates (GitHub releases) ----
    val updateAuto = f(K.updAuto, true);                suspend fun setUpdateAuto(v: Boolean) = p(K.updAuto, v)
    val updateLastCheck = f(K.updLast, 0L);             suspend fun setUpdateLastCheck(v: Long) = p(K.updLast, v)
    /** Newest version the user chose "Later" for; the automatic check does not ask again until a newer one appears. */
    val updateDismissed = f(K.updDismissed, "");        suspend fun setUpdateDismissed(v: String) = p(K.updDismissed, v)

    // ---- your own domain on Cloudflare (named tunnel); tokens are stored encrypted ----
    val cfDomain = f(K.cfDomain, "");                   suspend fun setCfDomain(v: String) = p(K.cfDomain, v.trim().lowercase())
    val cfTunnelToken: Flow<String> = ctx.vxStore.data.map { pr ->
        pr[K.cfTunnelToken]?.let { runCatching { Crypto.decryptString(it) }.getOrDefault("") } ?: ""
    }
    suspend fun setCfTunnelToken(v: String) = p(K.cfTunnelToken, if (v.isBlank()) "" else Crypto.encryptString(v.trim()))
    val cfApiToken: Flow<String> = ctx.vxStore.data.map { pr ->
        pr[K.cfApiToken]?.let { runCatching { Crypto.decryptString(it) }.getOrDefault("") } ?: ""
    }
    suspend fun setCfApiToken(v: String) = p(K.cfApiToken, if (v.isBlank()) "" else Crypto.encryptString(v.trim()))

    /** cloudflared transport: "http2" (default), "quic" (often faster on mobile networks) or "auto". */
    val tunnelProtocol = f(K.tunnelProto, "http2");     suspend fun setTunnelProtocol(v: String) = p(K.tunnelProto, v)

    // ---- FTP server ----
    val ftpPort = f(K.ftpPort, 2121);                   suspend fun setFtpPort(v: Int) = p(K.ftpPort, v)
    val ftpUser = f(K.ftpUser, "vaultx");               suspend fun setFtpUser(v: String) = p(K.ftpUser, v.trim().ifBlank { "vaultx" })
    /** HARDENED (fork): FTP password stored Keystore-encrypted like every other secret.
        Values written by older versions (plain text) are still read once and re-encrypted on next save. */
    val ftpPass: Flow<String> = ctx.vxStore.data.map { pr ->
        val raw = pr[K.ftpPass].orEmpty()
        if (raw.isEmpty()) "" else runCatching { Crypto.decryptString(raw) }.getOrDefault(raw)
    }
    suspend fun setFtpPass(v: String) = p(K.ftpPass, if (v.isEmpty()) "" else Crypto.encryptString(v))
    val ftpRandom = f(K.ftpRandom, false);              suspend fun setFtpRandom(v: Boolean) = p(K.ftpRandom, v)
    val ftpHidden = f(K.ftpHidden, false);              suspend fun setFtpHidden(v: Boolean) = p(K.ftpHidden, v)
    val ftpReadOnly = f(K.ftpReadOnly, false);          suspend fun setFtpReadOnly(v: Boolean) = p(K.ftpReadOnly, v)

    // ---- Google Drive (your own OAuth "Desktop app" client; secret and tokens are encrypted) ----
    val gdClientId = f(K.gdClientId, "");               suspend fun setGdClientId(v: String) = p(K.gdClientId, v.trim())
    val gdSecret: Flow<String> = ctx.vxStore.data.map { pr ->
        pr[K.gdSecret]?.let { runCatching { Crypto.decryptString(it) }.getOrDefault("") } ?: ""
    }
    suspend fun setGdSecret(v: String) = p(K.gdSecret, if (v.isBlank()) "" else Crypto.encryptString(v.trim()))
    /** Signed-in Google accounts (several allowed). Stored encrypted as one JSON text. */
    val gdAccounts: Flow<List<GdAccount>> = ctx.vxStore.data.map { pr ->
        val raw = pr[K.gdAccounts]
        if (raw != null) {
            parseAccounts(runCatching { Crypto.decryptString(raw) }.getOrDefault("[]"))
        } else {
            // sign-in made with v0.1.4 - v0.1.6 (single account)
            val old = pr[K.gdRefresh]?.let { runCatching { Crypto.decryptString(it) }.getOrDefault("") }.orEmpty()
            if (old.isEmpty()) emptyList() else listOf(
                GdAccount(
                    pr[K.gdEmail].orEmpty().ifBlank { "Google account" }, old,
                    pr[K.gdAccess]?.let { runCatching { Crypto.decryptString(it) }.getOrDefault("") }.orEmpty(), pr[K.gdExpiry] ?: 0L
                )
            )
        }
    }
    /** Email of the account that is used right now ("" = the first one). */
    val gdActive = f(K.gdActive, "");                   suspend fun setGdActive(v: String) = p(K.gdActive, v)

    private suspend fun saveGdAccounts(l: List<GdAccount>) {
        ctx.vxStore.edit { it[K.gdAccounts] = Crypto.encryptString(accountsJson(l)) }
    }
    suspend fun upsertGdAccount(a: GdAccount) { saveGdAccounts(gdAccounts.first().filter { it.email != a.email } + a) }
    suspend fun updateGdAccess(email: String, access: String, expiry: Long) {
        saveGdAccounts(gdAccounts.first().map { if (it.email == email) it.copy(access = access, expiry = expiry) else it })
    }
    suspend fun removeGdAccount(email: String) { saveGdAccounts(gdAccounts.first().filter { it.email != email }) }
}

data class GdAccount(val email: String, val refresh: String, val access: String, val expiry: Long)

/** Key of a channel in per-channel settings and in the upload list: "me" for Saved Messages (blank or "me"), else the chat id. */
fun chatKey(v: String): String = v.trim().let { if (it.isEmpty() || it == "me") "me" else it }

/**
 * Backup folders of one channel. Until any channel has its own list, the old global list applies to every channel.
 */
fun foldersOf(map: Map<String, Set<String>>, legacy: Set<String>, chat: String): Set<String> =
    map[chatKey(chat)] ?: if (map.isEmpty()) legacy else emptySet()

private fun parseFolderMap(raw: String?): Map<String, Set<String>> {
    if (raw.isNullOrBlank()) return emptyMap()
    return runCatching {
        val o = org.json.JSONObject(raw)
        o.keys().asSequence().associateWith { k ->
            val a = o.getJSONArray(k)
            (0 until a.length()).map { a.getString(it) }.toSet()
        }
    }.getOrDefault(emptyMap())
}

private fun folderMapJson(m: Map<String, Set<String>>): String {
    val o = org.json.JSONObject()
    m.forEach { (k, v) -> o.put(k, org.json.JSONArray(v.toList())) }
    return o.toString()
}

private fun parseAccounts(json: String): List<GdAccount> = runCatching {
    val a = org.json.JSONArray(json)
    (0 until a.length()).map {
        val o = a.getJSONObject(it)
        GdAccount(o.getString("email"), o.getString("refresh"), o.optString("access"), o.optLong("expiry"))
    }
}.getOrDefault(emptyList())

private fun accountsJson(l: List<GdAccount>): String {
    val a = org.json.JSONArray()
    l.forEach { a.put(org.json.JSONObject().put("email", it.email).put("refresh", it.refresh).put("access", it.access).put("expiry", it.expiry)) }
    return a.toString()
}
