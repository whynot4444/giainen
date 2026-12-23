package com.weirdstore.giainen

import net.sf.sevenzipjbinding.ExtractAskMode
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IArchiveExtractCallback
import net.sf.sevenzipjbinding.IArchiveOpenCallback
import net.sf.sevenzipjbinding.IArchiveOpenVolumeCallback
import net.sf.sevenzipjbinding.ICryptoGetTextPassword
import net.sf.sevenzipjbinding.IInArchive
import net.sf.sevenzipjbinding.IInStream
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.SevenZipException
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.RandomAccessFile

/** Một mục trong file nén. */
data class Entry(val index: Int, val path: String, val isDir: Boolean, val size: Long, val encrypted: Boolean)

/** Kết quả giải nén. */
data class ExtractResult(
    val ok: Boolean,
    val files: Int,
    val bytes: Long,
    val dest: File?,
    val deleted: List<File>,
    val error: String?,
    val needPassword: Boolean = false
)

class WrongPassword : Exception()

/** Đuôi file nén nhận. */
val ARCHIVE_EXTS = setOf("zip", "rar", "7z")

fun File.isArchive(): Boolean {
    val n = name.lowercase()
    if (n.substringAfterLast('.', "") !in ARCHIVE_EXTS) return false
    // RAR nhiều phần: chỉ hiện phần 1 (abc.part1.rar), ẩn part2, part3…
    val m = Regex("""\.part(\d+)\.rar$""").find(n) ?: return true
    return m.groupValues[1].toIntOrNull() == 1
}

/** Tên thư mục giải nén: bỏ đuôi + ".partN". */
fun archiveBaseName(f: File): String =
    f.name.replace(Regex("""(\.part\d+)?\.(zip|rar|7z)$""", RegexOption.IGNORE_CASE), "").ifBlank { f.nameWithoutExtension }

/**
 * Mở file nén bằng bộ máy 7-Zip. Theo dõi mọi file đã mở (RAR / 7z nhiều phần) để đóng + xóa sau.
 */
class ArchiveSession(val file: File, private val password: String?) : AutoCloseable {
    private val opened = LinkedHashMap<String, RandomAccessFile>()
    private var arc: IInArchive? = null
    val archive: IInArchive get() = arc!!

    private inner class OpenCb : IArchiveOpenCallback, IArchiveOpenVolumeCallback, ICryptoGetTextPassword {
        private var current = file.absolutePath
        override fun setTotal(files: Long?, bytes: Long?) {}
        override fun setCompleted(files: Long?, bytes: Long?) {}
        override fun getProperty(propID: PropID?): Any? = if (propID == PropID.NAME) current else null
        override fun getStream(filename: String?): IInStream? {
            val name = filename ?: return null
            val f = File(name).let { if (it.isAbsolute) it else File(file.parentFile, name) }
            if (!f.isFile) return null
            val raf = opened.getOrPut(f.absolutePath) { RandomAccessFile(f, "r") }
            raf.seek(0)
            current = f.absolutePath
            return RandomAccessFileInStream(raf)
        }
        override fun cryptoGetTextPassword(): String = password ?: throw SevenZipException("password")
    }

    init {
        val raf = RandomAccessFile(file, "r")
        opened[file.absolutePath] = raf
        arc = try {
            SevenZip.openInArchive(null, RandomAccessFileInStream(raf), OpenCb())
        } catch (e: Throwable) {
            close()
            if (password == null && (e.message ?: "").contains("password", true)) throw WrongPassword()
            throw e
        }
    }

    /** Các file đã mở (gồm mọi phần của file nhiều phần). */
    val volumes: List<File> get() = opened.keys.map { File(it) }

    fun entries(): List<Entry> = (0 until archive.numberOfItems).map { i ->
        Entry(
            index = i,
            path = (archive.getStringProperty(i, PropID.PATH) ?: "file$i").replace('\\', '/'),
            isDir = archive.getProperty(i, PropID.IS_FOLDER) as? Boolean ?: false,
            size = (archive.getProperty(i, PropID.SIZE) as? Long) ?: 0L,
            encrypted = archive.getProperty(i, PropID.ENCRYPTED) as? Boolean ?: false
        )
    }

    override fun close() {
        runCatching { arc?.close() }
        arc = null
        opened.values.forEach { runCatching { it.close() } }
    }
}

/**
 * Giải nén [file] vào [destParent]/<tên file> (hoặc thẳng [destParent] nếu [intoSubfolder] = false).
 * Chặn đường dẫn lạ (../), bỏ 1 cấp thư mục nếu file nén đã có sẵn thư mục cùng tên.
 * Xong hết mà không lỗi và [deleteAfter] thì xóa file nén (kể cả các phần .part2.rar…).
 */
fun extractArchive(
    file: File,
    destParent: File,
    intoSubfolder: Boolean,
    deleteAfter: Boolean,
    password: String?,
    isCancelled: () -> Boolean,
    onProgress: (done: Long, total: Long, current: String) -> Unit
): ExtractResult {
    val session = try {
        ArchiveSession(file, password)
    } catch (e: WrongPassword) {
        return ExtractResult(false, 0, 0, null, emptyList(), "File có mật khẩu", needPassword = true)
    } catch (e: Throwable) {
        return ExtractResult(false, 0, 0, null, emptyList(), "Không mở được: ${e.message ?: e.javaClass.simpleName}")
    }
    session.use { s ->
        val entries = s.entries()
        if (entries.any { it.encrypted } && password == null)
            return ExtractResult(false, 0, 0, null, emptyList(), "File có mật khẩu", needPassword = true)

        val base = archiveBaseName(file)
        val dest = if (intoSubfolder) File(destParent, base) else destParent
        // File nén có sẵn 1 thư mục gốc trùng tên -> bỏ bớt 1 cấp (tránh abc/abc/…)
        val roots = entries.map { it.path.trimStart('/').substringBefore('/') }.toSet()
        val strip = intoSubfolder && roots.size == 1 && roots.first().equals(base, true) &&
            entries.any { it.path.trimStart('/').contains('/') }

        val total = entries.filter { !it.isDir }.sumOf { it.size }.coerceAtLeast(1)
        // Dung lượng trống
        dest.mkdirs()
        val free = (dest.takeIf { it.exists() } ?: destParent).usableSpace
        if (free in 1 until total) {
            return ExtractResult(false, 0, 0, dest, emptyList(),
                "Không đủ chỗ trống: cần ${fmtSize(total)}, còn ${fmtSize(free)}")
        }
        val destCanon = dest.canonicalFile

        fun target(e: Entry): File? {
            var p = e.path.trimStart('/')
            if (strip) p = p.substringAfter('/', "")
            if (p.isBlank()) return null
            val parts = p.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.any { it == ".." }) return null
            val f = File(destCanon, parts.joinToString(File.separator)).canonicalFile
            return if (f.path.startsWith(destCanon.path + File.separator) || f == destCanon) f else null
        }

        var done = 0L
        var files = 0
        var failed: String? = null
        var badPassword = false

        val byIndex = entries.associateBy { it.index }
        val cb = object : IArchiveExtractCallback, ICryptoGetTextPassword {
            var out: BufferedOutputStream? = null
            var curName = ""
            override fun setTotal(t: Long) {}
            override fun setCompleted(c: Long) {}
            override fun cryptoGetTextPassword(): String = password ?: ""
            override fun getStream(index: Int, mode: ExtractAskMode?): ISequentialOutStream? {
                if (mode != ExtractAskMode.EXTRACT) return null
                val e = byIndex[index] ?: return null
                val t = target(e) ?: return null
                if (e.isDir) { t.mkdirs(); return null }
                t.parentFile?.mkdirs()
                curName = e.path.substringAfterLast('/')
                val o = BufferedOutputStream(t.outputStream(), 256 * 1024)
                out = o
                files++
                return ISequentialOutStream { data ->
                    if (isCancelled()) throw SevenZipException("Đã hủy")
                    o.write(data)
                    done += data.size
                    onProgress(done, total, curName)
                    data.size
                }
            }
            override fun prepareOperation(mode: ExtractAskMode?) {}
            override fun setOperationResult(result: ExtractOperationResult?) {
                runCatching { out?.close() }
                out = null
                if (result != ExtractOperationResult.OK && failed == null) {
                    val n = result?.name ?: "?"
                    if (n.contains("PASSWORD") || (password != null && (n.contains("CRC") || n.contains("DATA")))) badPassword = true
                    failed = "Lỗi ở \"$curName\": $n"
                }
            }
        }
        try {
            s.archive.extract(entries.map { it.index }.toIntArray(), false, cb)
        } catch (e: Throwable) {
            runCatching { cb.out?.close() }
            if (failed == null) failed = if (isCancelled()) "Đã hủy" else (e.message ?: e.javaClass.simpleName)
        }
        if (failed != null) {
            return ExtractResult(false, files, done, dest, emptyList(), failed, needPassword = badPassword)
        }
        // Thành công -> xóa sạch file nén (mọi phần)
        val vols = s.volumes
        val deleted = ArrayList<File>()
        if (deleteAfter) {
            s.close()
            vols.forEach { v -> if (v.delete()) deleted += v }
        }
        return ExtractResult(true, files, done, dest, deleted, null)
    }
}

fun fmtSize(b: Long): String = when {
    b >= 1L shl 30 -> String.format("%.2f GB", b / 1073741824.0)
    b >= 1L shl 20 -> String.format("%.1f MB", b / 1048576.0)
    b >= 1L shl 10 -> String.format("%.0f KB", b / 1024.0)
    else -> "$b B"
}
