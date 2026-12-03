package li.mof.kamigura.download

import android.util.AtomicFile
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import li.mof.kamigura.FileDimensionDto

@Serializable
internal data class OfflineArchiveStamp(val length: Long, val lastModified: Long) {
    companion object {
        fun read(archive: File): OfflineArchiveStamp? =
            if (archive.isFile) OfflineArchiveStamp(archive.length(), archive.lastModified()) else null
    }
}

internal object OfflinePageIndex {
    private const val Version = 1

    @Serializable
    private data class SavedIndex(
        val version: Int,
        val archive: OfflineArchiveStamp,
        val pdf: Boolean,
        val pages: List<FileDimensionDto>,
        val coverPageIndex: Int
    )

    fun fileFor(archive: File): File = File(archive.parentFile, "${archive.name}.pages.json")

    @Synchronized
    fun read(archive: File, record: OfflineIssueRecord): OfflineChapter? {
        val stamp = OfflineArchiveStamp.read(archive) ?: return null
        val saved = runCatching {
            AtomicFile(fileFor(archive)).openRead().bufferedReader().use {
                Json.decodeFromString<SavedIndex>(it.readText())
            }
        }.getOrNull() ?: return null
        if (saved.version != Version || saved.archive != stamp || saved.coverPageIndex !in saved.pages.indices) return null

        val pages = ArrayList<OfflinePage>(saved.pages.size)
        val dimensions = LinkedHashMap<Int, FileDimensionDto>(saved.pages.size)
        saved.pages.forEachIndexed { index, dimension ->
            val width = dimension.width ?: return null
            val height = dimension.height ?: return null
            val name = dimension.fileName ?: return null
            if (width <= 0 || height <= 0 || name.isBlank() ||
                dimension.pageNumber != index || dimension.isWide != (width > height)) return null
            pages += if (saved.pdf) {
                OfflinePage.PdfPage(archive.absolutePath, index, width, height)
            } else {
                OfflinePage.ArchiveEntry(archive.absolutePath, name, index)
            }
            dimensions[index] = dimension
        }
        if (OfflineArchiveStamp.read(archive) != stamp) return null
        return OfflineChapter(record, pages, dimensions, saved.coverPageIndex)
    }

    // Reconcile, reopen and removal can be called through separate repository instances.
    @Synchronized
    fun write(archive: File, stamp: OfflineArchiveStamp, chapter: OfflineChapter) {
        if (chapter.pages.isEmpty() || OfflineArchiveStamp.read(archive) != stamp) return
        val saved = SavedIndex(
            Version, stamp, chapter.pages.first() is OfflinePage.PdfPage,
            chapter.pages.map { chapter.dimensions.getValue(it.index) }, chapter.coverPageIndex
        )
        val bytes = Json.encodeToString(saved).toByteArray()
        val target = AtomicFile(fileFor(archive))
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            target.finishWrite(stream)
        } catch (error: Throwable) {
            target.failWrite(stream)
            throw error
        }
    }

    @Synchronized
    fun delete(archive: File) {
        AtomicFile(fileFor(archive)).delete()
    }
}
