package com.dparadox.vaultx.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface TrashDao {
    @Query("SELECT * FROM recycle_bin ORDER BY deletedAt DESC") fun all(): Flow<List<TrashItem>>
    @Query("SELECT * FROM recycle_bin") suspend fun list(): List<TrashItem>
    @Insert suspend fun insert(i: TrashItem)
    @Delete suspend fun delete(i: TrashItem)
}

@Dao
interface FavDao {
    @Query("SELECT * FROM recents ORDER BY openedAt DESC LIMIT 15") fun recents(): Flow<List<Recent>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun addRecent(r: Recent)
    @Query("SELECT * FROM favorites ORDER BY addedAt DESC") fun favorites(): Flow<List<Favorite>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun addFav(f: Favorite)
    @Query("DELETE FROM favorites WHERE path = :p") suspend fun removeFav(p: String)
    @Query("SELECT COUNT(*) FROM favorites WHERE path = :p") suspend fun isFav(p: String): Int
}

@Dao
interface TgDao {
    @Query("SELECT * FROM telegram_uploads ORDER BY uploadedAt DESC") fun all(): Flow<List<TgUpload>>
    /** Uploads that went to one channel ("me" = Saved Messages). */
    @Query("SELECT * FROM telegram_uploads WHERE chatId = :chat ORDER BY uploadedAt DESC") fun allFor(chat: String): Flow<List<TgUpload>>
    @Query("DELETE FROM telegram_uploads") suspend fun clearAll()
    @Query("SELECT * FROM telegram_uploads") suspend fun list(): List<TgUpload>
    @Query("SELECT COUNT(*) FROM telegram_uploads WHERE chatId = :chat AND messageId = :msg") suspend fun has(chat: String, msg: Long): Int
    @Query("SELECT COUNT(*) FROM telegram_uploads") suspend fun count(): Int
    @Insert suspend fun insert(u: TgUpload)
    @Query("DELETE FROM telegram_uploads WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM telegram_uploads WHERE id IN (:ids)") suspend fun deleteIds(ids: List<Long>)
    @Query("SELECT * FROM telegram_uploads WHERE chatId = :chat") suspend fun listFor(chat: String): List<TgUpload>
    @Query("UPDATE telegram_uploads SET fileName = :name, folderPath = :folder WHERE id = :id")
    suspend fun rename(id: Long, name: String, folder: String)
}

@Dao
interface QueueDao {
    @Query("SELECT * FROM upload_queue ORDER BY priority DESC, id ASC") fun all(): Flow<List<QueueItem>>
    @Query("SELECT * FROM upload_queue WHERE status = 'PENDING' ORDER BY priority DESC, id ASC LIMIT 1")
    suspend fun nextPending(): QueueItem?
    @Insert suspend fun insert(q: QueueItem): Long
    @Update suspend fun update(q: QueueItem)
    @Query("DELETE FROM upload_queue WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM upload_queue WHERE status = 'DONE'") suspend fun clearDone()
    @Query("UPDATE upload_queue SET status = 'PENDING', error = NULL WHERE status = 'FAILED'") suspend fun retryFailed()
    @Query("UPDATE upload_queue SET status = 'PENDING' WHERE status = 'UPLOADING'") suspend fun resetStuck()
    @Query("SELECT * FROM upload_queue WHERE id = :id") suspend fun byId(id: Long): QueueItem?
    @Query("UPDATE upload_queue SET status = :status WHERE id = :id") suspend fun setStatus(id: Long, status: String)
    @Query("UPDATE upload_queue SET partsDone = :done, partSize = :size WHERE id = :id") suspend fun setParts(id: Long, done: Int, size: Long)
    @Query("SELECT * FROM upload_queue WHERE status IN ('PENDING','UPLOADING')") suspend fun active(): List<QueueItem>
    @Query("SELECT * FROM upload_queue WHERE status != 'DONE' ORDER BY id ASC") suspend fun notDone(): List<QueueItem>
    @Query("SELECT COUNT(*) FROM upload_queue WHERE fp = :fp AND status != 'DONE' AND (chatId = :chat OR chatId IS NULL)")
    suspend fun queuedFp(fp: String, chat: String): Int
    @Query("DELETE FROM upload_queue") suspend fun clearAll()
    @Query("UPDATE upload_queue SET status = 'PAUSED' WHERE status IN ('PENDING','UPLOADING')") suspend fun pauseAll()
    @Query("UPDATE upload_queue SET status = 'PENDING', error = NULL WHERE status = 'PAUSED'") suspend fun resumeAll()
    @Query("DELETE FROM upload_queue WHERE status != 'DONE'") suspend fun cancelAll()
    @Query("UPDATE upload_queue SET status = 'PENDING', error = NULL WHERE status = 'FAILED' AND fp IS NOT NULL") suspend fun retryFailedBackups()
}

@Dao
interface BackupDao {
    /** Already backed up to this channel. Rows made before channels were tracked (chatId '') count for every channel. */
    @Query("SELECT COUNT(*) FROM backup_history WHERE fp = :fp AND (chatId = :chat OR chatId = '')")
    suspend fun has(fp: String, chat: String): Int
    @Query("DELETE FROM backup_history") suspend fun clearAll()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(r: BackupRecord)
    @Query("SELECT * FROM backup_history ORDER BY backedUpAt DESC LIMIT 500") fun recent(): Flow<List<BackupRecord>>
    @Query("SELECT COUNT(*) FROM backup_history") fun count(): Flow<Int>
    @Query("SELECT * FROM backup_history") suspend fun all(): List<BackupRecord>
    @Query("DELETE FROM backup_history WHERE fp = :fp AND chatId = :chat") suspend fun deleteRecord(fp: String, chat: String)
}

@Dao
interface TargetDao {
    @Query("SELECT * FROM backup_targets ORDER BY addedAt ASC") fun all(): Flow<List<BackupTarget>>
    @Query("SELECT * FROM backup_targets ORDER BY addedAt ASC") suspend fun list(): List<BackupTarget>
    @Query("SELECT COUNT(*) FROM backup_targets") suspend fun targetCount(): Int
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addTarget(t: BackupTarget): Long
    @Query("UPDATE backup_targets SET title = :title WHERE chatId = :chat") suspend fun rename(chat: String, title: String)
    @Query("DELETE FROM backup_targets WHERE chatId = :chat") suspend fun removeTarget(chat: String)
    @Query("SELECT * FROM backup_folders ORDER BY path ASC") fun allFolders(): Flow<List<BackupFolder>>
    @Query("SELECT * FROM backup_folders ORDER BY path ASC") suspend fun folderList(): List<BackupFolder>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addFolder(f: BackupFolder): Long
    @Query("DELETE FROM backup_folders WHERE chatId = :chat AND path = :path") suspend fun removeFolder(chat: String, path: String)
    @Query("DELETE FROM backup_folders WHERE chatId = :chat") suspend fun clearFolders(chat: String)
}

@Dao
interface ShareDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(s: ShareLink)
    @Query("UPDATE share_links SET active = 0 WHERE id = :id") suspend fun deactivate(id: String)
    @Query("UPDATE share_links SET active = 0") suspend fun deactivateAll()
}

@Dao
interface LogDao {
    @Insert suspend fun insert(l: AccessLog)
    @Query("SELECT * FROM access_logs WHERE linkId = :id ORDER BY at DESC LIMIT 500") suspend fun forLink(id: String): List<AccessLog>
}

@Dao
interface VaultDao {
    @Query("SELECT * FROM vault_items ORDER BY addedAt DESC") fun all(): Flow<List<VaultItem>>
    @Insert suspend fun insert(v: VaultItem)
    @Delete suspend fun delete(v: VaultItem)
}
