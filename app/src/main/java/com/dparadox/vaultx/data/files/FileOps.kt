package com.dparadox.vaultx.data.files

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.webkit.MimeTypeMap
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

enum class SortMode { NAME, SIZE, DATE, TYPE }
enum class FileKind { DIR, IMAGE, VIDEO, AUDIO, PDF, TEXT, ARCHIVE, APK, OTHER }

object FileOps {
    data class Volume(val name: String, val root: File, val total: Long, val free: Long)

    /**
     * Progress sink for long file operations. [done]/[total] are bytes for copy, move, compress and
     * extract, and item counts for permanent delete; total <= 0 means the size is not known yet
     * (indeterminate bar). Implementations may throw [OpCancelled] from [report] to stop the
     * operation (the notification Cancel button does exactly that), so every loop below reports
     * regularly and never swallows that exception.
     */
    fun interface Progress {
        fun report(done: Long, total: Long, name: String)
    }

    /** Thrown through [Progress.report] when the user cancels from the progress notification. */
    class OpCancelled : Exception("Cancelled")

    private const val CHUNK = 128 * 1024

    /** Copies [input] to [output] in chunks, reporting cumulative bytes. Returns bytes copied. */
    private fun pump(input: InputStream, output: OutputStream, base: Long, total: Long, name: String, progress: Progress?): Long {
        val buf = ByteArray(CHUNK)
        var done = base
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            output.write(buf, 0, r)
            done += r
            progress?.report(done, total, name)
        }
        return done
    }

    private val img = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    private val vid = setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "ts")
    private val aud = setOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus")
    private val txt = setOf("txt", "html", "htm", "css", "js", "json", "xml", "yaml", "yml", "md", "py", "vtt", "srt", "log", "sh", "kt", "java", "csv", "ini", "conf")
    private val arc = setOf("zip", "7z", "tar", "gz", "tgz")

    fun kind(f: File): FileKind {
        if (f.isDirectory) return FileKind.DIR
        val e = f.extension.lowercase()
        return when {
            e in img -> FileKind.IMAGE; e in vid -> FileKind.VIDEO; e in aud -> FileKind.AUDIO
            e == "pdf" -> FileKind.PDF; e in txt -> FileKind.TEXT; e in arc -> FileKind.ARCHIVE
            e == "apk" -> FileKind.APK; else -> FileKind.OTHER
        }
    }

    fun mime(f: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"

    fun formatSize(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB")
        var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < u.lastIndex) { v /= 1024; i++ }
        return String.format("%.1f %s", v, u[i])
    }

    fun volumes(ctx: Context): List<Volume> {
        fun vol(name: String, root: File): Volume {
            val s = StatFs(root.path)
            return Volume(name, root, s.totalBytes, s.availableBytes)
        }
        val list = mutableListOf(vol("Internal storage", Environment.getExternalStorageDirectory()))
        ctx.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { d ->
            val root = File(d.path.substringBefore("/Android"))
            if (root.exists()) runCatching {
                list += vol(if (Environment.isExternalStorageRemovable(d)) "SD card / USB" else "External storage", root)
            }
        }
        return list
    }

    fun list(dir: File, hidden: Boolean, sort: SortMode): List<File> {
        var raw = dir.listFiles()?.toList().orEmpty()
        // Android/data, Android/obb and system folders ("/", /system, ...) look empty to normal
        // apps. Root / Shizuku can read them all; without them a plain shell still lists the
        // world-readable rootfs read-only, like MT Manager does without root.
        if (raw.isEmpty() && PrivilegedAccess.isRestricted(dir)) {
            raw = if (PrivilegedAccess.enabled)
                runCatching { PrivilegedAccess.list(dir) }.getOrDefault(emptyList())
                    .ifEmpty { PrivilegedAccess.listPlain(dir) }
            else PrivilegedAccess.listPlain(dir)
        }
        val all = raw.filter { hidden || !it.name.startsWith(".") }
        val cmp: Comparator<File> = when (sort) {
            SortMode.NAME -> compareBy<File> { it.name.lowercase() }
            SortMode.SIZE -> compareByDescending<File> { it.length() }
            SortMode.DATE -> compareByDescending<File> { it.lastModified() }
            SortMode.TYPE -> compareBy<File>({ it.extension.lowercase() }, { it.name.lowercase() })
        }
        // Date sort mixes folders and files (newest first); the other modes keep folders on top.
        return if (sort == SortMode.DATE) all.sortedWith(cmp.then(compareBy<File> { it.name.lowercase() }))
        else all.sortedWith(compareByDescending<File> { it.isDirectory }.then(cmp))
    }

    /** Files of the same kind in the same folder (used for swipe / next-previous in viewers and players). */
    fun siblings(f: File, k: FileKind): List<File> {
        val p = f.parentFile ?: return listOf(f)
        val l = list(p, true, SortMode.DATE).filter { kind(it) == k }
        return if (l.any { it.path == f.path }) l else listOf(f)
    }

    fun search(root: File, q: String, limit: Int = 300): List<File> =
        root.walkTopDown().filter { it != root && it.name.contains(q, ignoreCase = true) }.take(limit).toList()

    fun unique(dir: File, name: String): File {
        // Android/data & Android/obb: java.io cannot see what is there, so ask Root / Shizuku for the names
        if (PrivilegedAccess.shouldUse(dir)) {
            val taken = runCatching { PrivilegedAccess.list(dir).map { it.name }.toSet() }.getOrDefault(emptySet())
            var n = name; var i = 1
            val base = name.substringBeforeLast('.', name)
            val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
            while (n in taken) { n = "$base ($i)$ext"; i++ }
            return File(dir, n)
        }
        var t = File(dir, name)
        if (!t.exists()) return t
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (t.exists()) { t = File(dir, "$base ($i)$ext"); i++ }
        return t
    }

    fun size(f: File): Long = if (PrivilegedAccess.shouldUse(f) && !f.isFile) runCatching { PrivilegedAccess.exec("du -sk '" + f.path.replace("'", "'\\''") + "'").substringBefore('\t').trim().toLong() * 1024 }.getOrDefault(0L)
        else if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Copies [src] to [dst] (which must not exist yet), reporting bytes copied. Cancelling deletes
     * the half-written file that was in progress, so a partial file never looks complete; files
     * already finished inside a folder copy stay.
     */
    fun copyTo(src: File, dst: File, progress: Progress? = null, knownTotal: Long = -1L) {
        if (PrivilegedAccess.shouldUse(src) || PrivilegedAccess.shouldUse(dst)) {
            // Shell copy (Root/Shizuku): no byte stream to measure or interrupt, so the bar is
            // indeterminate and Cancel can only take effect before/after the shell command.
            progress?.report(0, 0, src.name)
            PrivilegedAccess.copy(src, dst)
            progress?.report(1, 1, src.name)
            return
        }
        // Callers that already weighed a batch pass knownTotal so a big folder is not walked twice.
        val total = if (knownTotal >= 0) knownTotal else size(src)
        progress?.report(0, total, src.name)
        copyTree(src, dst, 0L, total, progress)
        progress?.report(total, total, src.name)
    }

    /** Recursive copy; returns cumulative bytes copied including [base]. */
    private fun copyTree(src: File, dst: File, base: Long, total: Long, progress: Progress?): Long {
        if (src.isDirectory) {
            require(dst.mkdirs() || dst.isDirectory) { "Could not create folder ${dst.name}" }
            var done = base
            // listFiles() is null (not empty) for an unreadable folder: fail loudly instead of
            // silently copying an empty folder, which a cross-volume move would then delete
            // the source of.
            val children = src.listFiles() ?: throw java.io.IOException("Could not read folder ${src.name}")
            children.forEach { child -> done = copyTree(child, File(dst, child.name), done, total, progress) }
            runCatching { dst.setLastModified(src.lastModified()) }
            return done
        }
        require(!dst.exists()) { "${dst.name} already exists" }
        dst.parentFile?.mkdirs()
        try {
            val done = src.inputStream().buffered().use { i ->
                dst.outputStream().buffered().use { o -> pump(i, o, base, total, src.name, progress) }
            }
            runCatching { dst.setLastModified(src.lastModified()) }
            return done
        } catch (e: Exception) {
            // Cancel or failure (disk full, source vanished): never leave a partial file
            // behind looking complete. dst was required not to exist above, so this is ours.
            dst.delete()
            throw e
        }
    }

    fun moveTo(src: File, dst: File, progress: Progress? = null, knownTotal: Long = -1L) {
        if (PrivilegedAccess.shouldUse(src) || PrivilegedAccess.shouldUse(dst)) {
            progress?.report(0, 0, src.name)
            PrivilegedAccess.move(src, dst)
            progress?.report(1, 1, src.name)
            return
        }
        // Same volume: a rename is instant, no size walk needed first.
        progress?.report(0, 0, src.name)
        if (src.renameTo(dst)) { progress?.report(1, 1, src.name); return }
        // Cross volume: copy with a real byte bar, then delete the source. Cancelling during the
        // copy removes the partial destination and leaves the source untouched; cancelling during
        // the delete phase stops between files (the destination copy is already complete).
        val total = if (knownTotal >= 0) knownTotal else size(src)
        copyTree(src, dst, 0L, total, progress)
        // Delete phase: the copy is complete, so this is past the point of no return. Keep the
        // bar at the copied total (deleteTree counts items, which would send a byte bar
        // backwards); a completion report does not cancel, so the source is always fully
        // removed and the caller's bookkeeping (recycle-bin row) always runs.
        deleteTree(src, progress?.let { p -> Progress { _, _, name -> p.report(total, total, name) } }, src.name)
        progress?.report(total, total, src.name)
    }

    /**
     * Permanently deletes [f] bottom-up, reporting items deleted out of the total item count.
     * Cancelling stops between items; what is already deleted stays deleted.
     */
    fun deleteTree(f: File, progress: Progress? = null, label: String = f.name) {
        if (PrivilegedAccess.shouldUse(f)) {
            progress?.report(0, 0, label)
            PrivilegedAccess.delete(f)
            progress?.report(1, 1, label)
            return
        }
        val all = ArrayList<File>()
        fun collect(x: File) {
            if (x.isDirectory && !java.nio.file.Files.isSymbolicLink(x.toPath())) {
                x.listFiles()?.forEach { collect(it) }
            }
            all += x
        }
        collect(f)
        val total = all.size.toLong()
        progress?.report(0, total, label)
        all.forEachIndexed { i, x ->
            progress?.report(i.toLong(), total, x.name)
            require(x.delete() || !x.exists()) { "Could not delete ${x.name}" }
        }
        progress?.report(total, total, label)
    }

    fun sha1(f: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val r = i.read(b); if (r < 0) break; md.update(b, 0, r) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---------- Archives ----------
    /**
     * Compresses [files] into [out], reporting input bytes read. Cancelling (or any failure)
     * deletes the partial archive so it is never mistaken for a finished one.
     */
    fun compress(files: List<File>, out: File, format: String, progress: Progress? = null) {
        val entries = mutableListOf<Pair<File, String>>()
        fun collect(f: File, prefix: String) {
            val name = prefix + f.name
            if (f.isDirectory) { entries += f to "$name/"; f.listFiles()?.forEach { collect(it, "$name/") } }
            else entries += f to name
        }
        files.forEach { collect(it, "") }
        val total = entries.sumOf { (f, _) -> if (f.isFile) f.length() else 0L }
        var done = 0L
        progress?.report(0, total, out.name)
        try {
            when (format) {
                "zip" -> ZipOutputStream(out.outputStream().buffered()).use { z ->
                    entries.forEach { (f, n) ->
                        z.putNextEntry(ZipEntry(n))
                        if (f.isFile) f.inputStream().buffered().use { done = pump(it, z, done, total, f.name, progress) }
                        z.closeEntry()
                    }
                }
                "7z" -> SevenZOutputFile(out).use { s ->
                    entries.forEach { (f, n) ->
                        s.putArchiveEntry(s.createArchiveEntry(f, n))
                        if (f.isFile) f.inputStream().buffered().use { i ->
                            val buf = ByteArray(CHUNK)
                            while (true) {
                                val r = i.read(buf); if (r < 0) break
                                s.write(buf, 0, r); done += r
                                progress?.report(done, total, f.name)
                            }
                        }
                        s.closeArchiveEntry()
                    }
                }
                "tar.gz" -> TarArchiveOutputStream(GzipCompressorOutputStream(out.outputStream().buffered())).use { t ->
                    t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    entries.forEach { (f, n) ->
                        t.putArchiveEntry(TarArchiveEntry(f, n))
                        if (f.isFile) f.inputStream().buffered().use { done = pump(it, t, done, total, f.name, progress) }
                        t.closeArchiveEntry()
                    }
                }
                else -> error("Unsupported format")
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        progress?.report(total, total, out.name)
    }

    fun isArchive(f: File) = kind(f) == FileKind.ARCHIVE

    /**
     * Extracts [archive] into [outDir], reporting bytes written against the archive's declared
     * uncompressed size (indeterminate when the format does not declare one, e.g. plain .gz).
     * Cancelling deletes the half-written file in progress; finished files stay.
     */
    fun extract(archive: File, outDir: File, progress: Progress? = null) {
        outDir.mkdirs()
        val root = outDir.canonicalPath
        fun target(name: String): File {
            val t = File(outDir, name)
            require(t.canonicalPath == root || t.canonicalPath.startsWith(root + File.separator)) { "Unsafe path in archive" }
            return t
        }
        // Writes one entry; on cancel/failure the partial file is removed before rethrowing.
        fun writeEntry(t: File, base: Long, total: Long, name: String, open: () -> InputStream): Long {
            t.parentFile?.mkdirs()
            try {
                return open().buffered().use { i -> t.outputStream().buffered().use { o -> pump(i, o, base, total, name, progress) } }
            } catch (e: Exception) {
                t.delete()
                throw e
            }
        }
        val n = archive.name.lowercase()
        when {
            n.endsWith(".zip") -> ZipFile(archive).use { z ->
                val list = z.entries().toList()
                val total = list.sumOf { if (it.isDirectory || it.size < 0) 0L else it.size }
                var done = 0L
                progress?.report(0, total, archive.name)
                for (e in list) {
                    val t = target(e.name)
                    if (e.isDirectory) t.mkdirs()
                    else done = writeEntry(t, done, total, t.name) { z.getInputStream(e) }
                }
                progress?.report(total, total, archive.name)
            }
            n.endsWith(".7z") -> SevenZFile(archive).use { s ->
                var done = 0L
                progress?.report(0, 0, archive.name) // entry sizes are only known as entries arrive
                while (true) {
                    val e = s.nextEntry ?: break
                    val t = target(e.name)
                    if (e.isDirectory) t.mkdirs() else {
                        t.parentFile?.mkdirs()
                        try {
                            t.outputStream().buffered().use { o ->
                                val buf = ByteArray(CHUNK)
                                while (true) {
                                    val r = s.read(buf); if (r < 0) break
                                    o.write(buf, 0, r); done += r
                                    progress?.report(done, 0, t.name)
                                }
                            }
                        } catch (ex: Exception) { t.delete(); throw ex }
                    }
                }
                progress?.report(done, done, archive.name)
            }
            n.endsWith(".tar.gz") || n.endsWith(".tgz") ->
                untar(TarArchiveInputStream(GzipCompressorInputStream(archive.inputStream().buffered())), progress) { target(it) }
            n.endsWith(".tar") -> untar(TarArchiveInputStream(archive.inputStream().buffered()), progress) { target(it) }
            n.endsWith(".gz") -> {
                val t = File(outDir, archive.nameWithoutExtension)
                progress?.report(0, 0, t.name)
                val done = writeEntry(t, 0L, 0L, t.name) { GzipCompressorInputStream(archive.inputStream().buffered()) }
                progress?.report(done, done, t.name)
            }
            else -> error("Unsupported archive")
        }
    }

    private fun untar(t: TarArchiveInputStream, progress: Progress?, target: (String) -> File) {
        var done = 0L
        progress?.report(0, 0, "") // tar is a stream: total size is not known up front
        t.use {
            while (true) {
                val e = t.nextTarEntry ?: break
                val f = target(e.name)
                if (e.isDirectory) f.mkdirs() else {
                    f.parentFile?.mkdirs()
                    try {
                        f.outputStream().buffered().use { o -> done = pump(t, o, done, 0L, f.name, progress) }
                    } catch (ex: Exception) { f.delete(); throw ex }
                }
            }
        }
        progress?.report(done, done, "")
    }
}
