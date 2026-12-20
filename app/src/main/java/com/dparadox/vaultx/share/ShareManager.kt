package com.dparadox.vaultx.share

import android.app.Application
import android.os.Environment
import com.dparadox.vaultx.data.Settings
import com.dparadox.vaultx.data.db.AccessLog
import com.dparadox.vaultx.data.db.AppDatabase
import com.dparadox.vaultx.data.db.ShareLink
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.security.SecretRedactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ShareManager(
    private val app: Application, private val db: AppDatabase,
    private val scope: CoroutineScope, private val settings: Settings
) {
    private val states = ConcurrentHashMap<String, LinkState>()
    private val tunnel = TunnelManager(app)
    private val loginHtml by lazy { app.assets.open("login.html").bufferedReader().use { it.readText() } }
    val ssh = SshTunnel(scope, File(app.filesDir, "ssh"))

    // ---- your own domain (Cloudflare named tunnel) ----
    private val cfHttp = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    private val domainHosts = ConcurrentHashMap<String, String>() // link id -> hostname
    private val cfLock = Mutex()
    @Volatile private var namedRunning = false
    private val NAMED = "named-domain"

    private suspend fun domainConfig(): DomainConfig? =
        DomainConfig.parse(settings.cfDomain.first(), settings.cfTunnelToken.first(), settings.cfApiToken.first())

    /** Tells Cloudflare which hostname goes to which local port (all active domain links). */
    private suspend fun pushIngress(cfg: DomainConfig) = cfLock.withLock {
        val rules = domainHosts.entries.mapNotNull { (id, host) -> states[id]?.let { host to it.port } }
        CloudflareApi.putIngress(cfHttp, cfg, rules)
    }

    private fun setDomainStatus(text: String) { domainHosts.keys.forEach { states[it]?.status = text } }

    private fun releaseDomain(id: String) {
        if (domainHosts.remove(id) == null) return
        scope.launch {
            runCatching { domainConfig()?.let { pushIngress(it) } }
            if (domainHosts.isEmpty() && namedRunning) { tunnel.stop(NAMED); namedRunning = false }
        }
    }

    data class LinkUi(
        val id: String, val name: String, val localUrl: String, val tunnelUrl: String?,
        val expiresAt: Long, val paused: Boolean, val traffic: Long, val failed: Int,
        val hasPassword: Boolean, val status: String, val online: Int, val username: String?
    )

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun lanIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private fun log(id: String, ip: String, ua: String, event: String, detail: String) {
        scope.launch(Dispatchers.IO) {
            runCatching { db.logDao().insert(AccessLog(linkId = id, ip = ip, userAgent = ua, event = event, detail = SecretRedactor.redact(detail), at = System.currentTimeMillis())) }
        }
    }

    /** @param mode "local" (Wi-Fi only), "quick" (free temporary trycloudflare link) or "domain" (your own domain) */
    suspend fun create(paths: List<String>, username: String?, password: String?, minutes: Int, mode: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val roots = paths.map { File(it) }.filter { it.exists() }.distinctBy { it.name }
                require(roots.isNotEmpty()) { "Nothing to share" }
                require(username.isNullOrBlank() || !password.isNullOrBlank()) { "A password is required when a username is set" }
                // HARDENED (fork): a public tunnel/domain link must never be password-less.
                require(mode == "local" || !password.isNullOrBlank()) { "A password is required for a public link" }
                val id = UUID.randomUUID().toString().take(8)
                val port = freePort()
                val s = LinkState(id, roots, username?.trim()?.takeIf { it.isNotEmpty() }, password?.takeIf { it.isNotBlank() }, System.currentTimeMillis() + minutes * 60_000L, port)
                s.server = ShareServer.start(s, loginHtml, { ip, ua, ev, d -> s.recentIps[ip] = System.currentTimeMillis(); log(id, ip, ua, ev, d) }) { kill(it, "too many wrong passwords") }
                s.localUrl = "http://${lanIp() ?: "127.0.0.1"}:$port"
                states[id] = s
                ShareService.sync(app, true)
                db.shareDao().insert(ShareLink(id, roots.joinToString { it.name }, s.password != null, s.expiresAt, true, System.currentTimeMillis()))
                if (mode == "domain") {
                    s.status = "connecting your domain…"
                    try {
                        val cfg = domainConfig() ?: throw IOException("Set up your domain in Settings → Custom domain first")
                        val host = UUID.randomUUID().toString().replace("-", "").take(12) + "." + cfg.domain
                        domainHosts[id] = host
                        pushIngress(cfg)
                        if (!namedRunning) {
                            namedRunning = true
                            val d = tunnel.startNamed(NAMED, cfg.tunnelToken, settings.cfPath.first(), settings.tunnelProtocol.first(), scope) { st ->
                                setDomainStatus(when (st) {
                                    "active" -> "active · your domain"
                                    "reconnecting" -> "tunnel reconnecting…"
                                    else -> "tunnel restarting…"
                                })
                            }
                            try { withTimeout(30_000) { d.await() } } catch (e: Exception) { tunnel.stop(NAMED); namedRunning = false; throw e }
                        }
                        s.tunnelUrl = "https://$host"
                        s.status = "active · your domain"
                    } catch (e: Exception) {
                        releaseDomain(id)
                        s.status = "local only: domain: ${e.message}"
                    }
                } else if (mode == "quick") {
                    s.status = "opening tunnel…"
                    var url: String? = null
                    var err = ""
                    var viaSsh = false
                    try {
                        val d = tunnel.start(id, port, settings.cfPath.first(), settings.tunnelProtocol.first(), scope,
                            onUrl = { u ->
                                s.tunnelUrl = u; s.status = "active · Cloudflare"
                                log(id, "-", "-", "TUNNEL_RESTARTED", "new address: $u")
                            },
                            onState = { st ->
                                s.status = when (st) {
                                    "active" -> "active · Cloudflare"
                                    "reconnecting" -> "tunnel reconnecting…"
                                    else -> "tunnel restarting… (the address will change)"
                                }
                            })
                        url = withTimeout(25_000) { d.await() }
                    } catch (e: Exception) { tunnel.stop(id); err = "cloudflared: ${e.message}" }
                    if (url == null) {
                        s.status = "trying SSH tunnel…"
                        try {
                            val d = ssh.start(id, port, reconnect = true,
                                onUrl = { u -> s.tunnelUrl = u; s.status = "active · SSH tunnel (slower)" },
                                onDown = { s.status = "tunnel dropped, reconnecting…" })
                            url = withTimeout(70_000) { d.await() }
                            viaSsh = true
                        } catch (e: Exception) { ssh.stop(id); err += " | ssh: ${e.message}" }
                    }
                    if (url != null) {
                        s.tunnelUrl = url
                        if (viaSsh) s.status = "active · SSH tunnel (slower)"
                        else if (!s.status.startsWith("tunnel")) s.status = "active · Cloudflare"
                    } else s.status = "local only: $err"
                } else s.status = "active (local network)"
                scope.launch { delay(maxOf(0L, s.expiresAt - System.currentTimeMillis())); kill(id, "expired") }
                id
            }
        }

    fun kill(id: String, reason: String) {
        val s = states.remove(id) ?: return
        log(id, "-", "-", "LINK_DISABLED", reason)
        tunnel.stop(id)
        ssh.stop(id)
        releaseDomain(id)
        scope.launch(Dispatchers.IO) {
            runCatching { s.server?.stop(200, 500) }
            runCatching { db.shareDao().deactivate(id) }
        }
        if (states.isEmpty()) ShareService.sync(app, false)
    }

    fun killAll() { states.keys.toList().forEach { kill(it, "stopped") } }

    fun setPaused(id: String, paused: Boolean) { states[id]?.let { it.paused = paused; log(id, "-", "-", if (paused) "PAUSED" else "RESUMED", "") } }

    fun tunnelBinary(custom: String): File? = tunnel.binary(custom)

    fun activeCount() = states.size

    fun snapshot(): List<LinkUi> {
        val now = System.currentTimeMillis()
        return states.values.sortedBy { it.expiresAt }.map { s ->
            LinkUi(s.id, s.roots.joinToString { it.name }, s.localUrl, s.tunnelUrl, s.expiresAt, s.paused,
                s.traffic.get(), s.failed.get(), s.password != null, s.status,
                s.recentIps.values.count { now - it < 60_000 }, s.username)
        }
    }

    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    suspend fun logs(id: String): List<AccessLog> = db.logDao().forLink(id)

    fun format(l: AccessLog) = "${fmt.format(Date(l.at))}  ${l.event}  ${l.ip}  ${l.detail}  [${l.userAgent.take(60)}]"

    suspend fun exportLogs(id: String): File = withContext(Dispatchers.IO) {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "VaultX").apply { mkdirs() }
        val f = FileOps.unique(dir, "share_log_$id.txt")
        f.writeText(logs(id).reversed().joinToString("\n") { format(it) })
        f
    }
}
