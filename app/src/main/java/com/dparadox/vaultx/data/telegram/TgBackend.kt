package com.dparadox.vaultx.data.telegram

import com.dparadox.vaultx.data.Settings
import kotlinx.coroutines.flow.first
import java.io.File

data class Sent(val messageId: Long, val fileId: String, val chatId: String)

/** A file that already sits in the destination chat (found by reading its history, TDLib only). */
data class RemoteFile(
    val chatId: String, val messageId: Long, val fileId: String,
    val fileName: String, val fileSize: Long, val folderPath: String, val date: Long
)

/** A channel/group the user can upload to. kind: channel | group, role: owner | admin | bot */
data class ChatInfo(val id: Long, val title: String, val kind: String, val role: String)

/** Common interface so upload/backup/restore code does not care whether Bot API or TDLib is used. */
interface TgBackend {
    suspend fun getMe(): Result<String>
    /**
     * [chatId] = channel to send to ("" = the channel selected in settings). [onProgress] receives the number of
     * bytes of [file] sent so far (called from background threads).
     */
    suspend fun sendDocument(file: File, caption: String?, chatId: String = "", onProgress: ((Long) -> Unit)? = null): Result<Sent>
    /** Aborts the upload that is running right now (its sendDocument returns a failure). */
    fun cancelUpload()
    /**
     * Everything uploaded to [chatId] ("" = the destination chat selected in settings, "me" = Saved Messages).
     * Bot API cannot read chat history, so it returns a failure and callers must not treat that as "chat is empty".
     */
    suspend fun listRemote(chatId: String = ""): Result<List<RemoteFile>>
    suspend fun pinMessage(chatId: String, messageId: Long): Result<Unit>
    suspend fun unpinMessage(chatId: String, messageId: Long): Result<Unit>
    /** [onProgress] receives the number of bytes of this file downloaded so far (background threads). */
    suspend fun download(fileId: String, dest: File, onProgress: ((Long) -> Unit)? = null): Result<File>
    /** Largest file one message can carry; bigger files are split into parts. */
    suspend fun maxUploadBytes(): Long
    /** The pinned document of the destination chat (the newest database backup), or null. */
    suspend fun pinnedDocument(): Result<RemoteFile?>
    suspend fun listChats(): Result<List<ChatInfo>>
    suspend fun createChat(title: String, channel: Boolean): Result<ChatInfo>
    /** Edit the caption of a message that was uploaded earlier. */
    suspend fun editCaption(chatId: String, messageId: Long, caption: String): Result<Unit>
    /** Deletes the message (and with it the file) from the chat for everybody. */
    suspend fun deleteMessage(chatId: String, messageId: Long): Result<Unit>
    /** Send an already uploaded file again to the current destination (no second upload). */
    suspend fun resend(chatId: String, messageId: Long, fileId: String): Result<Sent>
}

/** Picks Bot API or TDLib according to Settings → Telegram → Mode. */
class TgRouter(private val bot: TelegramApi, private val td: TdlibClient, private val settings: Settings) : TgBackend {
    private suspend fun b(): TgBackend = if (settings.tgMode.first() == "tdlib") td else bot
    override suspend fun getMe() = b().getMe()
    override suspend fun sendDocument(file: File, caption: String?, chatId: String, onProgress: ((Long) -> Unit)?) =
        b().sendDocument(file, caption, chatId, onProgress)
    // Only one backend can have an upload running, so cancel both.
    override fun cancelUpload() { bot.cancelUpload(); td.cancelUpload() }
    override suspend fun listRemote(chatId: String) = b().listRemote(chatId)
    override suspend fun pinMessage(chatId: String, messageId: Long) = b().pinMessage(chatId, messageId)
    override suspend fun unpinMessage(chatId: String, messageId: Long) = b().unpinMessage(chatId, messageId)
    override suspend fun download(fileId: String, dest: File, onProgress: ((Long) -> Unit)?) = b().download(fileId, dest, onProgress)
    override suspend fun maxUploadBytes() = b().maxUploadBytes()
    override suspend fun pinnedDocument() = b().pinnedDocument()
    override suspend fun listChats() = b().listChats()
    override suspend fun createChat(title: String, channel: Boolean) = b().createChat(title, channel)
    override suspend fun editCaption(chatId: String, messageId: Long, caption: String) = b().editCaption(chatId, messageId, caption)
    override suspend fun deleteMessage(chatId: String, messageId: Long) = b().deleteMessage(chatId, messageId)
    override suspend fun resend(chatId: String, messageId: Long, fileId: String) = b().resend(chatId, messageId, fileId)
}
