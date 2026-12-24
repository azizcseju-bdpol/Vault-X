package com.dparadox.vaultx.data.telegram

import android.content.Context
import android.os.Build
import com.dparadox.vaultx.data.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * TDLib (user-account) backend: no 50 MB / 20 MB Bot API limits (2 GB per file).
 * Needs api_id + api_hash from https://my.telegram.org (entered once in Settings) and a one-time phone login.
 * Empty Chat ID = "Saved Messages".
 */
private const val TDLIB_DATA_VERSION = "1.8.72"

class TdlibClient(private val ctx: Context, private val settings: Settings) : TgBackend {
    enum class Step { IDLE, STARTING, WAIT_PHONE, WAIT_CODE, WAIT_PASSWORD, READY }

    private val _step = MutableStateFlow(Step.IDLE)
    val step: StateFlow<Step> = _step
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** Where the login code was sent, e.g. "Code sent to the Telegram app on your other device (+8801…)". */
    private val _codeHint = MutableStateFlow("")
    val codeHint: StateFlow<String> = _codeHint
    /** Name of the next delivery method TDLib offers for "Resend code" (e.g. "SMS"), or empty. */
    private val _nextCodeWay = MutableStateFlow("")
    val nextCodeWay: StateFlow<String> = _nextCodeWay

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var client: Client? = null
    private var meId = 0L
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<TdApi.Message>>()
    /** Upload progress listeners by TDLib file id. */
    private val progressFor = ConcurrentHashMap<Int, (Long) -> Unit>()
    private val downloadProgressFor = ConcurrentHashMap<Int, (Long) -> Unit>()
    @Volatile private var sendingChat = 0L
    @Volatile private var sendingTemp = 0L

    private fun deferredFor(id: Long): CompletableDeferred<TdApi.Message> =
        pending.computeIfAbsent(id) { CompletableDeferred() }

    @Volatile private var waitingParams = false

    @Synchronized
    fun start() {
        if (client != null) {
            // Client already exists but never got valid API credentials: send them again.
            if (waitingParams) scope.launch { sendParams() }
            return
        }
        _error.value = null
        _step.value = Step.STARTING
        // Marker: if the process dies natively inside TDLib, the next launch sees this file (see VaultXApp).
        runCatching { startFlag().writeText("1") }
        try {
            runCatching { Client.execute(TdApi.SetLogVerbosityLevel(1)) }
            client = Client.create({ obj -> onUpdate(obj) }, { /* update handler exception */ }, { /* default exception handler */ })
        } catch (t: Throwable) {
            client = null
            runCatching { startFlag().delete() }
            _step.value = Step.IDLE
            _error.value = "TDLib failed to start: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun startFlag() = File(ctx.filesDir, "td_starting.flag")

    private fun onUpdate(obj: TdApi.Object) {
        // Clear the crash marker only once TDLib has opened its saved database (any state after the parameters step).
        if (obj is TdApi.UpdateAuthorizationState && obj.authorizationState !is TdApi.AuthorizationStateWaitTdlibParameters
            && startFlag().exists()) {
            runCatching { startFlag().delete() }
            runCatching { File(ctx.filesDir, "td_wiped.flag").delete() }
        }
        when (obj) {
            is TdApi.UpdateAuthorizationState -> handleAuth(obj.authorizationState)
            is TdApi.UpdateFile -> {
                progressFor[obj.file.id]?.invoke(obj.file.remote.uploadedSize)
                downloadProgressFor[obj.file.id]?.invoke(obj.file.local.downloadedSize)
            }
            is TdApi.UpdateMessageSendSucceeded -> deferredFor(obj.oldMessageId).complete(obj.message)
            is TdApi.UpdateMessageSendFailed -> deferredFor(obj.oldMessageId)
                .completeExceptionally(IOException("Telegram refused the message: " + obj.toString().take(300)))
            else -> {}
        }
    }

    private fun handleAuth(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> { waitingParams = true; scope.launch { sendParams() } }
            is TdApi.AuthorizationStateWaitPhoneNumber -> _step.value = Step.WAIT_PHONE
            is TdApi.AuthorizationStateWaitCode -> {
                val info = state.codeInfo
                val via = wayOf(info.type)
                _codeHint.value = "Code sent via $via to ${info.phoneNumber.orEmpty().let { if (it.startsWith("+")) it else "+$it" }}" +
                    (if (info.timeout > 0) ". You can resend after ${info.timeout} s." else ".")
                _nextCodeWay.value = info.nextType?.let { wayOf(it) }.orEmpty()
                _step.value = Step.WAIT_CODE
            }
            is TdApi.AuthorizationStateWaitPassword -> _step.value = Step.WAIT_PASSWORD
            is TdApi.AuthorizationStateReady -> { _step.value = Step.READY; scope.launch { afterReady() } }
            is TdApi.AuthorizationStateClosed -> { client = null; waitingParams = false; _step.value = Step.IDLE }
            is TdApi.AuthorizationStateClosing, is TdApi.AuthorizationStateLoggingOut -> Unit
            else -> _error.value = "Unsupported login step: ${state.javaClass.simpleName}"
        }
    }

    // Matched by class name so this keeps compiling when TDLib adds new code types.
    private fun wayOf(type: TdApi.Object): String {
        val n = type.javaClass.simpleName
        return when {
            n.contains("TelegramMessage") -> "the Telegram app (open the official chat named \"Telegram\" on your other device)"
            n.contains("Sms") -> "SMS"
            n.contains("MissedCall") -> "a missed call (the last digits of the caller number are the code)"
            n.contains("FlashCall") -> "a flash call"
            n.contains("Call") -> "a phone call"
            n.contains("Fragment") -> "Fragment"
            else -> n.removePrefix("AuthenticationCodeType")
        }
    }

    private suspend fun sendParams() {
        val id = settings.tdApiId.first().toIntOrNull()
        val hash = settings.tdApiHash.first()
        if (id == null || hash.isBlank()) {
            _error.value = "Enter API ID and API hash first (my.telegram.org)"
            return
        }
        waitingParams = false
        val dir = File(ctx.filesDir, "tdlib")
        // TDLib aborts the whole app ("Wrong version") on data written by a different TDLib build, so wipe it first.
        val stamp = File(ctx.filesDir, "tdlib_version.txt")
        if (runCatching { stamp.readText() }.getOrNull() != TDLIB_DATA_VERSION) {
            dir.deleteRecursively()
            runCatching { stamp.writeText(TDLIB_DATA_VERSION) }
        }
        dir.mkdirs()
        val p = TdApi.SetTdlibParameters().apply {
            useTestDc = false
            databaseDirectory = File(dir, "db").path
            filesDirectory = File(dir, "files").path
            databaseEncryptionKey = ByteArray(0)
            useFileDatabase = true
            useChatInfoDatabase = true
            useMessageDatabase = true
            useSecretChats = false
            apiId = id
            apiHash = hash
            systemLanguageCode = "en"
            deviceModel = Build.MODEL
            systemVersion = Build.VERSION.RELEASE
            applicationVersion = "0.1.0"
        }
        sendReporting(p)
    }

    private suspend fun afterReady() {
        runCatching { meId = (call(TdApi.GetMe()) as TdApi.User).id }
        runCatching { call(TdApi.LoadChats().apply { limit = 200 }) }
    }

    private fun sendReporting(fn: TdApi.Function<*>) {
        client?.send(fn) { r -> if (r is TdApi.Error) _error.value = r.message }
    }

    private suspend fun call(fn: TdApi.Function<*>): TdApi.Object = suspendCancellableCoroutine { c ->
        val cl = client
        if (cl == null) { c.resumeWithException(IOException("TDLib not started")); return@suspendCancellableCoroutine }
        cl.send(fn) { r ->
            if (r is TdApi.Error) c.resumeWithException(IOException(r.message)) else c.resume(r)
        }
    }

    // ---- login steps called from Settings UI ----
    fun submitPhone(phone: String) {
        _error.value = null
        val clean = phone.filter { it.isDigit() || it == '+' }
        if (clean.removePrefix("+").length < 7) { _error.value = "Enter the full phone number with country code, e.g. +8801XXXXXXXXX"; return }
        if (!clean.startsWith("+") && clean.startsWith("0")) { _error.value = "Start with the country code, e.g. +8801XXXXXXXXX (not 01…)"; return }
        sendReporting(TdApi.SetAuthenticationPhoneNumber().apply { phoneNumber = if (clean.startsWith("+")) clean else "+$clean" })
    }

    /** Asks TDLib to send the login code again (usually by the next method, e.g. SMS). */
    @Suppress("UNCHECKED_CAST")
    fun resendCode() {
        _error.value = null
        try {
            // Newer TDLib builds take a ResendCodeReason, older ones take no argument.
            val cls = TdApi.ResendAuthenticationCode::class.java
            val withReason = cls.constructors.firstOrNull { it.parameterTypes.size == 1 }
            val fn = if (withReason != null) {
                val reason = Class.forName("org.drinkless.tdlib.TdApi\$ResendCodeReasonUserRequest").getDeclaredConstructor().newInstance()
                withReason.newInstance(reason)
            } else cls.getDeclaredConstructor().newInstance()
            sendReporting(fn as TdApi.Function<*>)
        } catch (t: Throwable) {
            _error.value = "Could not resend: ${t.message}"
        }
    }
    fun submitCode(code: String) { _error.value = null; sendReporting(TdApi.CheckAuthenticationCode().apply { this.code = code.trim() }) }
    fun submitPassword(pw: String) { _error.value = null; sendReporting(TdApi.CheckAuthenticationPassword().apply { password = pw }) }
    fun logout() { sendReporting(TdApi.LogOut()) }

    private suspend fun ready() {
        if (settings.tdApiId.first().isBlank() || settings.tdApiHash.first().isBlank())
            throw IOException("Set API ID and API hash in Settings → Telegram → TDLib")
        if (client == null) start()
        if (client == null) throw IOException(_error.value ?: "TDLib could not be started")
        withTimeoutOrNull(30_000) {
            _step.first { it == Step.READY || it == Step.WAIT_PHONE || it == Step.WAIT_CODE || it == Step.WAIT_PASSWORD }
        }
        if (_step.value != Step.READY) throw IOException("TDLib is not logged in. Open Settings → Telegram and log in.")
        if (meId == 0L) afterReady()
    }

    private suspend fun resolveChat(explicit: String = ""): Long {
        val s = explicit.ifBlank { settings.tgChat.first() }.trim()
        if (s.isBlank() || s == "me") {
            call(TdApi.CreatePrivateChat().apply { userId = meId; force = true })
            return meId
        }
        val id = s.toLongOrNull() ?: throw IOException("Chat ID must be a number (or empty for Saved Messages)")
        try { call(TdApi.GetChat().apply { chatId = id }) }
        catch (e: IOException) {
            runCatching { call(TdApi.LoadChats().apply { limit = 200 }) }
            call(TdApi.GetChat().apply { chatId = id })
        }
        return id
    }

    override suspend fun getMe(): Result<String> = withContext(Dispatchers.IO) {
        runCatching { ready(); (call(TdApi.GetMe()) as TdApi.User).firstName + " (TDLib)" }
    }

    override suspend fun sendDocument(file: File, caption: String?, chatId: String, onProgress: ((Long) -> Unit)?): Result<Sent> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            require(file.length() > 0) { "Empty file" }
            val target = resolveChat(chatId)
            // Stored as the settings key ("me" for Saved Messages) so the upload list can find it again.
            val key = com.dparadox.vaultx.data.chatKey(chatId.ifBlank { settings.tgChat.first() })
            val text = (caption ?: file.name).take(1000)
            val content = TdApi.InputMessageDocument().apply {
                document = TdApi.InputDocument(TdApi.InputFileLocal(file.path), null, false)
                this.caption = TdApi.FormattedText(text, emptyArray<TdApi.TextEntity>())
            }
            val temp = call(TdApi.SendMessage().apply { this.chatId = target; inputMessageContent = content }) as TdApi.Message
            sendingChat = target; sendingTemp = temp.id
            val localFileId = (temp.content as? TdApi.MessageDocument)?.document?.document?.id
            if (localFileId != null && onProgress != null) progressFor[localFileId] = onProgress
            try {
                val done = deferredFor(temp.id).await()
                val doc = (done.content as TdApi.MessageDocument).document.document
                Sent(done.id, doc.remote.id, key)
            } finally {
                pending.remove(temp.id)
                if (localFileId != null) progressFor.remove(localFileId)
                if (sendingTemp == temp.id) sendingTemp = 0L
            }
        }
    }

    /** Stops the running upload: the message that is still "sending" is deleted, which makes TDLib abort the transfer. */
    override fun cancelUpload() {
        val temp = sendingTemp
        val chat = sendingChat
        if (temp == 0L) return
        pending[temp]?.completeExceptionally(IOException("Cancelled"))
        client?.send(TdApi.DeleteMessages().apply { chatId = chat; messageIds = longArrayOf(temp); revoke = true }) { _ -> }
    }

    // ---- reading what is already in the destination chat ----

    private fun remoteOf(m: TdApi.Message, chat: Long): RemoteFile? {
        val file: TdApi.File
        val name: String
        val caption: String
        when (val c = m.content) {
            is TdApi.MessageDocument -> { file = c.document.document; name = c.document.fileName.orEmpty(); caption = c.caption.text.orEmpty() }
            is TdApi.MessageVideo -> { file = c.video.video; name = c.video.fileName.orEmpty(); caption = c.caption.text.orEmpty() }
            is TdApi.MessageAudio -> { file = c.audio.audio; name = c.audio.fileName.orEmpty(); caption = c.caption.text.orEmpty() }
            else -> return null
        }
        val cap = caption.trim()
        // Vault X writes the caption as "folder/name", so a caption that ends with the file name carries the folder.
        val folder = if (name.isNotBlank() && cap.endsWith(name) && cap.length > name.length) cap.removeSuffix(name).trimEnd('/') else ""
        val shown = name.ifBlank { cap.substringAfterLast('/').ifBlank { "file_${m.id}" } }
        return RemoteFile(chat.toString(), m.id, file.remote.id, shown, file.size.toLong(), folder, m.date * 1000L)
    }

    /** Every document / video / audio message of the destination chat, newest first. */
    override suspend fun listRemote(chatId: String): Result<List<RemoteFile>> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            val chat = resolveChat(chatId)
            val key = com.dparadox.vaultx.data.chatKey(chatId.ifBlank { settings.tgChat.first() })
            val out = ArrayList<RemoteFile>()
            var from = 0L
            var emptyRuns = 0
            var rounds = 0
            var seen = 0
            var total = -1
            var complete = false
            while (rounds++ < 500) {
                val res = call(TdApi.GetChatHistory().apply {
                    this.chatId = chat; fromMessageId = from; offset = 0; limit = 100; onlyLocal = false
                }) as TdApi.Messages
                if (total < 0) total = res.totalCount
                val msgs = res.messages?.filterNotNull().orEmpty()
                if (msgs.isEmpty()) {
                    if (total > 0 && seen == 0) throw java.io.IOException("Telegram history is still loading; refresh again in a moment. Nothing was removed.")
                    // TDLib may answer with nothing while it is still loading from the server: ask once more.
                    if (++emptyRuns >= 2) { complete = true; break }
                    kotlinx.coroutines.delay(400)
                    continue
                }
                emptyRuns = 0
                seen += msgs.size
                msgs.forEach { m -> remoteOf(m, chat)?.let { out += it.copy(chatId = key) } }
                val next = msgs.last().id
                if (next == from) { complete = true; break }
                from = next
                if (total in 1..seen) { complete = true; break }
            }
            if (!complete) throw java.io.IOException("Telegram history is too large to refresh safely; nothing was removed.")
            out.distinctBy { it.messageId }
        }
    }

    override suspend fun pinMessage(chatId: String, messageId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            call(TdApi.PinChatMessage().apply {
                this.chatId = chatOf(chatId); this.messageId = messageId; disableNotification = true; onlyForSelf = false
            })
            Unit
        }
    }

    override suspend fun unpinMessage(chatId: String, messageId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            call(TdApi.UnpinChatMessage().apply { this.chatId = chatOf(chatId); this.messageId = messageId })
            Unit
        }
    }

    override suspend fun maxUploadBytes(): Long = 2000L * 1024 * 1024

    override suspend fun pinnedDocument(): Result<RemoteFile?> = withContext(Dispatchers.IO) {
        runCatching<RemoteFile?> {
            ready()
            val chat = resolveChat()
            val m = call(TdApi.GetChatPinnedMessage().apply { chatId = chat }) as TdApi.Message
            remoteOf(m, chat) ?: throw IOException("The pinned message is not a file")
        }
    }

    override suspend fun download(fileId: String, dest: File, onProgress: ((Long) -> Unit)?): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            val remote = call(TdApi.GetRemoteFile().apply { remoteFileId = fileId }) as TdApi.File
            if (onProgress != null) downloadProgressFor[remote.id] = onProgress
            val f = try {
                call(TdApi.DownloadFile().apply {
                    this.fileId = remote.id; priority = 32; offset = 0; limit = 0; synchronous = true
                }) as TdApi.File
            } finally {
                downloadProgressFor.remove(remote.id)
            }
            require(f.local.isDownloadingCompleted) { "Download did not complete" }
            dest.parentFile?.mkdirs()
            File(f.local.path).copyTo(dest, overwrite = true)
            runCatching { call(TdApi.DeleteFile().apply { this.fileId = remote.id }) } // free TDLib's cache copy
            dest
        }
    }

    // ---- streaming: read any byte range of an uploaded file without downloading all of it ----
    class StreamFile(val tdId: Int, val size: Long)

    /** Resolves an uploaded file for ranged reading. */
    suspend fun streamOpen(remoteId: String): StreamFile = withContext(Dispatchers.IO) {
        ready()
        val f = call(TdApi.GetRemoteFile().apply { this.remoteFileId = remoteId }) as TdApi.File
        StreamFile(f.id, if (f.size > 0) f.size else f.expectedSize)
    }

    class StreamLink(val tdId: Int, val size: Long, val name: String, val mime: String)

    /** Finds the video of a Telegram message link (https://t.me/channel/123): works for public channels and groups, and for private ones you are a member of. */
    suspend fun streamResolveLink(url: String): StreamLink = withContext(Dispatchers.IO) {
        ready()
        val info = call(TdApi.GetMessageLinkInfo().apply { this.url = url }) as TdApi.MessageLinkInfo
        var msg: TdApi.Message? = info.message
        if (msg == null && info.chatId != 0L) {
            // TDLib did not hand over the message itself: ask for it by the id in the link (server id << 20)
            val n = Regex("(\\d+)(?:\\?[^/]*)?$").find(url.trim().trimEnd('/'))?.groupValues?.get(1)?.toLongOrNull()
            if (n != null) msg = runCatching {
                call(TdApi.GetMessage().apply { chatId = info.chatId; messageId = n shl 20 }) as TdApi.Message
            }.getOrNull()
        }
        val m = msg ?: error("Could not open this message. Is the link public, or are you a member of that chat?")
        val c = m.content
        val file: TdApi.File; val name: String; val mime: String
        when (c) {
            is TdApi.MessageVideo -> { file = c.video.video; name = c.video.fileName; mime = c.video.mimeType }
            is TdApi.MessageDocument -> { file = c.document.document; name = c.document.fileName; mime = c.document.mimeType }
            is TdApi.MessageAnimation -> { file = c.animation.animation; name = c.animation.fileName; mime = c.animation.mimeType }
            else -> error("This message does not contain a video")
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        require(mime.startsWith("video/") || ext in setOf("mp4", "mkv", "webm", "mov", "m4v", "avi", "3gp", "ts")) { "This message does not contain a video" }
        val size = if (file.size > 0) file.size else file.expectedSize
        require(size > 0) { "Telegram did not report the file size" }
        StreamLink(file.id, size, name.ifBlank { "video." + (mime.substringAfter('/', "mp4")) }, mime)
    }

    /** Downloads bytes [offset, offset+len) (TDLib keeps them at their real offsets in its cache file) and returns them. */
    suspend fun streamRead(tdId: Int, offset: Long, len: Int, size: Long): ByteArray = withContext(Dispatchers.IO) {
        ready()
        val n = minOf(len.toLong(), size - offset).toInt()
        require(n > 0) { "Nothing to read" }
        val f = call(TdApi.DownloadFile().apply {
            fileId = tdId; priority = 32; this.offset = offset; limit = n.toLong(); synchronous = true
        }) as TdApi.File
        java.io.RandomAccessFile(f.local.path, "r").use { r ->
            r.seek(offset)
            ByteArray(n).also { r.readFully(it) }
        }
    }

    /** Frees TDLib's cached copy of a streamed file. */
    suspend fun streamClose(tdId: Int) = withContext(Dispatchers.IO) {
        runCatching { call(TdApi.DeleteFile().apply { fileId = tdId }) }
        Unit
    }

    // ---- destination picker support ----
    private fun role(st: TdApi.ChatMemberStatus): String? = when (st) {
        is TdApi.ChatMemberStatusCreator -> "owner"
        is TdApi.ChatMemberStatusAdministrator -> "admin"
        else -> null
    }

    private suspend fun chatInfo(id: Long): ChatInfo? = try {
        val chat = call(TdApi.GetChat().apply { chatId = id }) as TdApi.Chat
        when (val t = chat.type) {
            is TdApi.ChatTypeSupergroup -> {
                val sg = call(TdApi.GetSupergroup().apply { supergroupId = t.supergroupId }) as TdApi.Supergroup
                role(sg.status)?.let { ChatInfo(id, chat.title, if (t.isChannel) "channel" else "group", it) }
            }
            is TdApi.ChatTypeBasicGroup -> {
                val bg = call(TdApi.GetBasicGroup().apply { basicGroupId = t.basicGroupId }) as TdApi.BasicGroup
                role(bg.status)?.let { ChatInfo(id, chat.title, "group", it) }
            }
            else -> null
        }
    } catch (e: Exception) { null }

    /** Channels and groups you own or administer (so you can post files there). */
    override suspend fun listChats(): Result<List<ChatInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            runCatching { call(TdApi.LoadChats().apply { limit = 200 }) }
            val ids = (call(TdApi.GetChats().apply { limit = 200 }) as TdApi.Chats).chatIds
            coroutineScope { ids.map { id -> async { chatInfo(id) } }.awaitAll().filterNotNull() }
        }
    }

    override suspend fun createChat(title: String, channel: Boolean): Result<ChatInfo> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            val chat = call(TdApi.CreateNewSupergroupChat().apply {
                this.title = title; isChannel = channel; description = "Created by Vault X"
            }) as TdApi.Chat
            ChatInfo(chat.id, chat.title, if (channel) "channel" else "group", "owner")
        }
    }

    // ---- edit / resend of messages that were already sent ----

    private fun chatOf(chatId: String): Long = chatId.toLongOrNull() ?: meId

    /** Changes the caption of an uploaded message (the file itself is kept). */
    override suspend fun editCaption(chatId: String, messageId: Long, caption: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            call(TdApi.EditMessageCaption().apply {
                this.chatId = chatOf(chatId)
                this.messageId = messageId
                this.caption = TdApi.FormattedText(caption.take(1000), emptyArray<TdApi.TextEntity>())
            })
            Unit
        }
    }

    /** Deletes an uploaded message from the chat for everybody. */
    override suspend fun deleteMessage(chatId: String, messageId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            call(TdApi.DeleteMessages().apply {
                this.chatId = chatOf(chatId)
                this.messageIds = longArrayOf(messageId)
                this.revoke = true
            })
            Unit
        }
    }

    /** Sends the already-uploaded file again to the current upload destination, without uploading it twice. */
    override suspend fun resend(chatId: String, messageId: Long, fileId: String): Result<Sent> = withContext(Dispatchers.IO) {
        runCatching {
            ready()
            val target = resolveChat()
            val res = call(TdApi.ForwardMessages().apply {
                this.chatId = target
                this.fromChatId = chatOf(chatId)
                this.messageIds = longArrayOf(messageId)
                this.sendCopy = true
                this.removeCaption = false
            }) as TdApi.Messages
            val temp = res.messages?.firstOrNull { it != null } ?: throw IOException("Telegram did not accept the copy")
            val done = deferredFor(temp.id).await()
            pending.remove(temp.id)
            Sent(done.id, fileId, target.toString())
        }
    }
}
