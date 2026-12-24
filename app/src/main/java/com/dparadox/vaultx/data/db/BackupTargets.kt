package com.dparadox.vaultx.data.db

import com.dparadox.vaultx.ServiceLocator
import com.dparadox.vaultx.data.chatKey
import com.dparadox.vaultx.data.foldersOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Backup channels and their folders. They are kept in the upload database (so they are part of the database export
 * and of the pinned Telegram backup). Several channels can be selected at once, each with its own folders.
 */
object BackupTargets {
    private val mutex = Mutex()

    /** Copies the single channel + folder list of Vault X 0.1.8 and older into the database, once. */
    suspend fun ensureSeeded(sl: ServiceLocator) = mutex.withLock {
        val s = sl.settings
        if (s.targetsSeeded.first()) return@withLock
        val dao = sl.db.targetDao()
        if (dao.targetCount() == 0) {
            val chat = s.tgChat.first()
            val map = s.backupFolderMap.first()
            val legacy = s.backupFolders.first()
            if (chat.isNotBlank() || map.isNotEmpty() || legacy.isNotEmpty()) {
                val key = chatKey(chat)
                val title = s.tgChatName.first().ifBlank { if (key == "me") "Saved Messages" else key }
                dao.addTarget(BackupTarget(key, title))
                foldersOf(map, legacy, key).forEach { dao.addFolder(BackupFolder(key, it)) }
                // other channels that already had their own folder list
                map.forEach { (k, list) ->
                    if (k != key && list.isNotEmpty()) {
                        dao.addTarget(BackupTarget(k, if (k == "me") "Saved Messages" else k))
                        list.forEach { dao.addFolder(BackupFolder(k, it)) }
                    }
                }
            }
        }
        s.setTargetsSeeded(true)
    }

    /**
     * Saves the channels ticked in the picker ([selected] = chat key to title). Channels that were un-ticked stop
     * receiving backups; their folder lists are kept, so ticking them again brings the folders back.
     * If the channel used for browsing / manual uploads is no longer selected, the first selected one takes over.
     */
    suspend fun saveSelection(sl: ServiceLocator, selected: List<Pair<String, String>>) {
        ensureSeeded(sl)
        val dao = sl.db.targetDao()
        val existing = dao.list().associateBy { it.chatId }
        val keys = selected.map { it.first }.toSet()
        existing.keys.filter { it !in keys }.forEach { dao.removeTarget(it) }
        for ((k, t) in selected) {
            val old = existing[k]
            if (old == null) dao.addTarget(BackupTarget(k, t)) else if (old.title != t) dao.rename(k, t)
        }
        val active = chatKey(sl.settings.tgChat.first())
        if (selected.isEmpty()) { sl.settings.setTgChat(""); sl.settings.setTgChatName("") } else if (active !in keys) setActive(sl, selected.first().first, selected.first().second)
    }

    /** The channel that the Cloud tab shows and that manual uploads from Files go to. */
    suspend fun setActive(sl: ServiceLocator, key: String, title: String) {
        sl.settings.setTgChat(if (key == "me") "" else key)
        sl.settings.setTgChatName(title)
    }
}
