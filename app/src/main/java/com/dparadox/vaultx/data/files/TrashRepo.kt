package com.dparadox.vaultx.data.files

import android.os.Environment
import com.dparadox.vaultx.data.Settings
import com.dparadox.vaultx.data.db.TrashDao
import com.dparadox.vaultx.data.db.TrashItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

class TrashRepo(private val dao: TrashDao, private val settings: Settings) {
    val items = dao.all()

    private fun dir() = File(Environment.getExternalStorageDirectory(), ".VaultXTrash").apply { mkdirs() }

    suspend fun trash(f: File, progress: FileOps.Progress? = null, knownSize: Long = -1L) = withContext(Dispatchers.IO) {
        // Android/data & Android/obb (Root/Shizuku): the recycle bin cannot hold them, so they are deleted for good.
        if (com.dparadox.vaultx.data.files.PrivilegedAccess.shouldUse(f)) {
            progress?.report(0, 0, f.name)
            com.dparadox.vaultx.data.files.PrivilegedAccess.delete(f)
            progress?.report(1, 1, f.name)
            return@withContext
        }
        val t = FileOps.unique(dir(), f.name)
        val size = if (knownSize >= 0) knownSize else FileOps.size(f)
        try {
            FileOps.moveTo(f, t, progress, size)
        } catch (e: Exception) {
            // Cancelled/failed before the move completed: the source is still there, so remove
            // the partial copy instead of leaving an invisible orphan in the bin folder with
            // no database row to restore it from.
            if (f.exists()) runCatching { FileOps.deleteTree(t) }
            throw e
        }
        dao.insert(TrashItem(originalPath = f.path, trashPath = t.path, name = f.name, size = size, deletedAt = System.currentTimeMillis()))
    }

    /** Deletes for good: nothing goes to the recycle bin. */
    suspend fun deleteNow(f: File, progress: FileOps.Progress? = null) = withContext(Dispatchers.IO) {
        // deleteTree reports items deleted and honours notification Cancel between items.
        FileOps.deleteTree(f, progress)
    }

    suspend fun restore(i: TrashItem, progress: FileOps.Progress? = null) = withContext(Dispatchers.IO) {
        val orig = File(i.originalPath)
        val parent = orig.parentFile ?: Environment.getExternalStorageDirectory()
        parent.mkdirs()
        val src = File(i.trashPath)
        val dst = FileOps.unique(parent, i.name)
        try {
            FileOps.moveTo(src, dst, progress, i.size)
        } catch (e: Exception) {
            // Same orphan guard as trash(): source still in the bin, so drop the partial copy
            // and keep the row pointing at the intact original.
            if (src.exists()) runCatching { FileOps.deleteTree(dst) }
            throw e
        }
        dao.delete(i)
    }

    suspend fun deleteForever(i: TrashItem, progress: FileOps.Progress? = null) = withContext(Dispatchers.IO) {
        FileOps.deleteTree(File(i.trashPath), progress, i.name); dao.delete(i)
    }

    suspend fun empty(progress: FileOps.Progress? = null) {
        val list = dao.list()
        list.forEachIndexed { idx, item ->
            // Map each item onto its slice of the overall bar.
            deleteForever(item) { done, total, name ->
                val frac = if (total > 0) done.toFloat() / total else 0f
                progress?.report(((idx + frac) * 1000).toLong(), (list.size * 1000).toLong(), name)
            }
        }
    }

    suspend fun autoClean() {
        val days = settings.trashDays.first()
        if (days <= 0) return
        val limit = System.currentTimeMillis() - days * 86_400_000L
        dao.list().filter { it.deletedAt < limit }.forEach { deleteForever(it) }
    }
}
