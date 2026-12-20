package com.dparadox.vaultx.share

import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Logger
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Answers every login prompt with an empty string so "no key / no password" services let us in. */
private class AnonUserInfo : UserInfo, UIKeyboardInteractive {
    override fun getPassphrase(): String? = null
    override fun getPassword(): String? = ""
    override fun promptPassword(message: String?) = true
    override fun promptPassphrase(message: String?) = false
    override fun promptYesNo(message: String?) = true
    override fun showMessage(message: String?) {}
    override fun promptKeyboardInteractive(
        destination: String?, name: String?, instruction: String?, prompt: Array<out String>?, echo: BooleanArray?
    ): Array<String>? = Array(prompt?.size ?: 0) { "" }
}

/**
 * Pure-JVM public tunnel (the equivalent of `ssh -R 80:localhost:PORT user@host`) that uses Android's own DNS.
 * Providers are tried in order. With reconnect = true the tunnel is re-opened automatically (with back-off)
 * whenever the connection drops, e.g. after the phone switches networks or sleeps; onUrl reports the new URL.
 */
class SshTunnel(private val scope: CoroutineScope, private val keyDir: File) {
    private data class Provider(val host: String, val user: String, val regex: Regex)

    private val providers = listOf(
        Provider("localhost.run", "nokey", Regex("https://[a-z0-9-]+\\.lhr\\.life|https://(?!admin\\.|localhost\\.)[a-z0-9]{6,}\\.localhost\\.run")),
        Provider("serveo.net", "vaultx", Regex("https://[a-z0-9-]+\\.serveo(?:usercontent)?\\.(?:net|com)"))
    )
    private val sessions = ConcurrentHashMap<String, Session>()
    private val stopped = ConcurrentHashMap.newKeySet<String>()

    private fun addIdentity(jsch: JSch) {
        keyDir.mkdirs()
        val priv = File(keyDir, "id_rsa")
        if (!priv.exists() || !File(keyDir, "id_rsa.pub").exists()) {
            val kp = KeyPair.genKeyPair(jsch, KeyPair.RSA, 2048)
            priv.outputStream().use { kp.writePrivateKey(it) }
            File(keyDir, "id_rsa.pub").outputStream().use { kp.writePublicKey(it, "vaultx") }
            kp.dispose()
        }
        jsch.addIdentity(priv.absolutePath)
    }

    fun start(
        id: String, port: Int,
        reconnect: Boolean = false, onUrl: (String) -> Unit = {}, onDown: () -> Unit = {},
        onLog: (String) -> Unit = {}
    ): CompletableDeferred<String> {
        stopped.remove(id)
        val result = CompletableDeferred<String>()
        scope.launch(Dispatchers.IO) {
            JSch.setLogger(object : Logger {
                override fun isEnabled(level: Int) = true
                override fun log(level: Int, message: String?) {
                    val m = message ?: return
                    if (m.contains("proposal") || m.contains("is not available") || m.startsWith("Check")) return
                    onLog("[jsch] $m")
                }
            })
            val errors = mutableListOf<String>()
            var attempt = 0
            while (!stopped.contains(id)) {
                var gotUrl = false
                for (p in providers) {
                    if (stopped.contains(id)) break
                    onLog("[ssh] trying ${p.host} …")
                    try {
                        gotUrl = runProvider(id, port, p, onLog, result, onUrl)
                    } catch (e: Exception) {
                        errors += "${p.host}: ${e.javaClass.simpleName} ${e.message}"
                        onLog("[ssh] ${p.host} failed: ${e.javaClass.simpleName}: ${e.message}")
                    } finally {
                        sessions.remove(id)?.disconnect()
                    }
                    if (gotUrl) break
                }
                if (!reconnect || stopped.contains(id)) break
                attempt = if (gotUrl) 0 else attempt + 1
                onDown()
                val wait = minOf(30L, 3L * (attempt + 1))
                onLog("[ssh] tunnel down, reconnecting in ${wait}s")
                delay(wait * 1000)
            }
            if (!result.isCompleted) result.completeExceptionally(IllegalStateException(errors.joinToString(" | ").ifBlank { "ssh tunnel closed" }))
        }
        return result
    }

    /** @return true if a public URL was obtained during this session. */
    private fun runProvider(
        id: String, port: Int, p: Provider, onLog: (String) -> Unit,
        result: CompletableDeferred<String>, onUrl: (String) -> Unit
    ): Boolean {
        val jsch = JSch()
        addIdentity(jsch)
        // HARDENED (fork): trust-on-first-use host key pinning. The first key seen for a
        // provider is stored in known_hosts; if the key later CHANGES, the connection is
        // rejected (possible MITM) instead of silently accepted.
        keyDir.mkdirs()
        val knownHosts = File(keyDir, "known_hosts").apply { if (!exists()) createNewFile() }
        jsch.setKnownHosts(knownHosts.absolutePath)
        val fileRepo = jsch.hostKeyRepository
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray?): Int {
                val r = fileRepo.check(host, key)
                if (r == HostKeyRepository.NOT_INCLUDED && host != null && key != null) {
                    runCatching { fileRepo.add(HostKey(host, key), null) }
                    onLog("[ssh] pinned host key for $host (first use)")
                    return HostKeyRepository.OK
                }
                if (r == HostKeyRepository.CHANGED) onLog("[ssh] WARNING: host key for $host changed - refusing to connect")
                return r
            }
            override fun add(hostkey: HostKey?, ui: UserInfo?) = fileRepo.add(hostkey, ui)
            override fun remove(host: String?, type: String?) = fileRepo.remove(host, type)
            override fun remove(host: String?, type: String?, key: ByteArray?) = fileRepo.remove(host, type, key)
            override fun getHostKey(): Array<HostKey> = fileRepo.hostKey
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = fileRepo.getHostKey(host, type)
            override fun getKnownHostsRepositoryID(): String = fileRepo.knownHostsRepositoryID
        }
        val s = jsch.getSession(p.user, p.host, 22)
        s.setConfig("StrictHostKeyChecking", "yes")
        s.setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password")
        s.setConfig("enable_auth_none", "no") // JSch fork option; ignored when unsupported
        s.setUserInfo(AnonUserInfo())
        s.setPassword("")
        s.setServerAliveInterval(20_000)
        s.setServerAliveCountMax(3)
        onLog("[ssh] connecting (key login)…")
        s.connect(25_000)
        sessions[id] = s
        onLog("[ssh] authenticated")
        s.setPortForwardingR(80, "localhost", port)
        onLog("[ssh] remote port forward ok")
        val ch = s.openChannel("shell") as ChannelShell
        val input = ch.inputStream
        ch.connect()
        onLog("[ssh] waiting for public URL…")
        var found = false
        input.bufferedReader().forEachLine { line ->
            onLog(line)
            if (!found) p.regex.find(line)?.let { found = true; result.complete(it.value); onUrl(it.value) }
        }
        onLog("[ssh] session with ${p.host} closed")
        return found
    }

    fun stop(id: String) { stopped.add(id); sessions.remove(id)?.disconnect() }
}
