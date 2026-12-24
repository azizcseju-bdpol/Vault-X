package com.dparadox.vaultx.data.telegram

import com.dparadox.vaultx.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Telegram Bot API client (HTTPS only, no native libs).
 * Official server: upload <= 50 MB, download <= 20 MB.
 * Point "Bot API base URL" at a self-hosted telegram-bot-api server for up to 2 GB.
 */
/** Multipart file body that reports how many bytes were handed to the network. */
private class ProgressBody(private val file: File, private val onProgress: ((Long) -> Unit)?) : RequestBody() {
    override fun contentType() = "application/octet-stream".toMediaType()
    override fun contentLength() = file.length()
    override fun writeTo(sink: BufferedSink) {
        val out = sink.outputStream()
        file.inputStream().use { input ->
            val buf = ByteArray(32 * 1024)
            var sent = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                sent += n
                onProgress?.invoke(sent)
            }
        }
    }
}

class TelegramApi(private val http: OkHttpClient, private val settings: Settings) : TgBackend {
    @Volatile private var running: okhttp3.Call? = null
    override fun cancelUpload() { running?.cancel() }

    private data class Conf(val token: String, val chat: String, val base: String)

    private suspend fun conf(): Conf {
        val t = settings.tgToken.first(); val c = settings.tgChat.first(); val b = settings.tgBase.first().trimEnd('/')
        require(t.isNotBlank() && c.isNotBlank()) { "Set bot token and chat ID in Settings" }
        return Conf(t, c, b)
    }

    override suspend fun listChats(): Result<List<ChatInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            val t = settings.tgToken.first(); val b = settings.tgBase.first().trimEnd('/')
            require(t.isNotBlank()) { "Set the bot token first" }
            val allowed = java.net.URLEncoder.encode("[\"my_chat_member\",\"message\",\"channel_post\"]", "UTF-8")
            val arr = call(Request.Builder().url("$b/bot$t/getUpdates?timeout=0&allowed_updates=$allowed").build()).getJSONArray("result")
            val map = LinkedHashMap<Long, ChatInfo>()
            for (i in 0 until arr.length()) {
                val u = arr.getJSONObject(i)
                val chat = (u.optJSONObject("my_chat_member") ?: u.optJSONObject("channel_post") ?: u.optJSONObject("message"))
                    ?.optJSONObject("chat") ?: continue
                val type = chat.optString("type")
                if (type == "private") continue
                map[chat.getLong("id")] = ChatInfo(chat.getLong("id"), chat.optString("title", "chat"), if (type == "channel") "channel" else "group", "bot")
            }
            map.values.toList()
        }
    }

    override suspend fun createChat(title: String, channel: Boolean): Result<ChatInfo> =
        Result.failure(IOException("Bots cannot create chats. Switch to TDLib mode, or create it in Telegram and add the bot as admin."))

    private fun call(req: Request, retried: Boolean = false, track: Boolean = false): JSONObject {
        val httpCall = http.newCall(req)
        if (track) running = httpCall
        try {
            httpCall.execute().use { r ->
                val body = r.body?.string().orEmpty()
                val j = try { JSONObject(body) } catch (e: Exception) { throw IOException("HTTP ${r.code}") }
                if (!j.optBoolean("ok")) {
                    val wait = j.optJSONObject("parameters")?.optInt("retry_after", 0) ?: 0
                    if (r.code == 429 && wait in 1..120 && !retried) {
                        Thread.sleep(wait * 1000L + 500)
                        return call(req, true, track)
                    }
                    throw IOException(j.optString("description", "HTTP ${r.code}"))
                }
                return j
            }
        } finally {
            if (track) running = null
        }
    }

    override suspend fun listRemote(chatId: String): Result<List<RemoteFile>> =
        Result.failure(IOException("The Bot API cannot read channel history. Switch to TDLib mode to list everything in the channel."))

    override suspend fun pinMessage(chatId: String, messageId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val c = conf()
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId)
                .addFormDataPart("message_id", messageId.toString())
                .addFormDataPart("disable_notification", "true")
                .build()
            call(Request.Builder().url("${c.base}/bot${c.token}/pinChatMessage").post(body).build())
            Unit
        }
    }

    override suspend fun unpinMessage(chatId: String, messageId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val c = conf()
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId)
                .addFormDataPart("message_id", messageId.toString())
                .build()
            call(Request.Builder().url("${c.base}/bot${c.token}/unpinChatMessage").post(body).build())
            Unit
        }
    }

    override suspend fun getMe(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val c = conf()
            call(Request.Builder().url("${c.base}/bot${c.token}/getMe").build())
                .getJSONObject("result").optString("username")
        }
    }

    override suspend fun sendDocument(file: File, caption: String?, chatId: String, onProgress: ((Long) -> Unit)?): Result<Sent> = withContext(Dispatchers.IO) {
        runCatching {
            val c = conf()
            val target = chatId.trim().ifBlank { c.chat }
            val limit = if (c.base == "https://api.telegram.org") 50L * 1024 * 1024 else 2000L * 1024 * 1024
            require(file.length() > 0) { "Empty file" }
            require(file.length() <= limit) { "Larger than ${limit / 1048576} MB Bot API limit" }
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", target)
                .addFormDataPart("caption", (caption ?: file.name).take(1000))
                .addFormDataPart("document", file.name, ProgressBody(file, onProgress))
                .build()
            val res = call(Request.Builder().url("${c.base}/bot${c.token}/sendDocument").post(body).build(), track = true)
                .getJSONObject("result")
            Sent(res.getLong("message_id"), res.getJSONObject("document").getString("file_id"), target)
        }
    }

    override suspend fun maxUploadBytes(): Long =
        runCatching { if (conf().base == "https://api.telegram.org") 50L * 1024 * 1024 else 2000L * 1024 * 1024 }.getOrDefault(50L * 1024 * 1024)

    override suspend fun pinnedDocument(): Result<RemoteFile?> = withContext(Dispatchers.IO) {
        runCatching<RemoteFile?> {
            val c = conf()
            val url = "${c.base}/bot${c.token}/getChat?chat_id=${java.net.URLEncoder.encode(c.chat, "UTF-8")}"
            val chat = call(Request.Builder().url(url).build()).getJSONObject("result")
            val pm = chat.optJSONObject("pinned_message") ?: throw IOException("No pinned message in the chat")
            val d = pm.optJSONObject("document") ?: throw IOException("The pinned message is not a file")
            RemoteFile(c.chat, pm.getLong("message_id"), d.getString("file_id"), d.optString("file_name"), d.optLong("file_size"), "", pm.optLong("date") * 1000L)
        }
    }

    override suspend fun download(fileId: String, dest: File, onProgress: ((Long) -> Unit)?): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val c = conf()
            val path = call(Request.Builder().url("${c.base}/bot${c.token}/getFile?file_id=$fileId").build())
                .getJSONObject("result").getString("file_path")
            dest.parentFile?.mkdirs()
            http.newCall(Request.Builder().url("${c.base}/file/bot${c.token}/$path").build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code} (Bot API download limit is 20 MB)")
                r.body!!.byteStream().use { i ->
                    dest.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            done += n
                            onProgress?.invoke(done)
                        }
                    }
                }
            }
            dest
        }
    }

    override suspend fun editCaption(chatId: String, messageId: Long, caption: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val c = conf()
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId)
                .addFormDataPart("message_id", messageId.toString())
                .addFormDataPart("caption", caption.take(1000))
                .build()
            call(Request.Builder().url("${c.base}/bot${c.token}/editMessageCaption").post(body).build())
            Unit
        }
    }

    override suspend fun deleteMessage(chatId: String, messageId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val c = conf()
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId.ifBlank { c.chat })
                .addFormDataPart("message_id", messageId.toString())
                .build()
            call(Request.Builder().url("${c.base}/bot${c.token}/deleteMessage").post(body).build())
            Unit
        }
    }

    override suspend fun resend(chatId: String, messageId: Long, fileId: String): Result<Sent> = withContext(Dispatchers.IO) {
        runCatching {
            val c = conf()
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", c.chat)
                .addFormDataPart("from_chat_id", chatId)
                .addFormDataPart("message_id", messageId.toString())
                .build()
            val res = call(Request.Builder().url("${c.base}/bot${c.token}/copyMessage").post(body).build())
                .getJSONObject("result")
            Sent(res.getLong("message_id"), fileId, c.chat)
        }
    }
}
