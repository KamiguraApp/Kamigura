package li.mof.kamigura

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import li.mof.kamigura.download.OfflineChapter
import li.mof.kamigura.download.OfflineIssueRecord
import li.mof.kamigura.download.OfflineIssueRepository
import li.mof.kamigura.download.OfflinePage
import li.mof.kamigura.download.OfflinePageIndex
import li.mof.kamigura.download.decodeOfflinePage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineInspectionTimingTest {
    @Test
    fun timesInspectionOfLargeOfflineChapters() {
        assumeTrue("Pass -e offlineInspectionTiming true to generate the large fixtures",
            InstrumentationRegistry.getArguments().getString("offlineInspectionTiming") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = OfflineIssueRepository(context)
        val directory = createTempDirectory(context.cacheDir.toPath(), "offline-inspection-").toFile()
        try {
            val cbz = File(directory, "large.cbz")
            val epub = File(directory, "large.epub")
            val pdf = File(directory, "large.pdf")
            val portrait = rasterPage(1600, 2400)
            val landscape = rasterPage(2400, 1600)
            try {
                val images = listOf(portrait.jpeg(), landscape.jpeg())
                writeCbz(cbz, images)
                writeEpub(epub, images)
                writePdf(pdf, portrait, landscape)
            } finally {
                portrait.recycle()
                landscape.recycle()
            }

            val cbzChapter = measure(repository, cbz, coverIndex = 37) { "pages/${it + 1}.jpg" }
            val epubChapter = measure(repository, epub) { "OPS/pages/${PageCount - it}.jpg" }
            val pdfChapter = measure(repository, pdf) { "page-$it.pdf" }
            runBlocking {
                for (file in listOf(cbz, epub, pdf)) measureFirstIndexedOpen(repository, file)
                assertRenderSize(cbzChapter.pages.first(), 800, 1200)
                assertRenderSize(epubChapter.pages.first(), 800, 1200)
                assertRenderSize(pdfChapter.pages.first(), 2730, 4096)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun measureFirstIndexedOpen(repository: OfflineIssueRepository, file: File) {
        EpubDownloadServer(archive = file).use { server ->
            repository.withDownloadedIndexFixture(server, expectedPageCount = PageCount) { session, record ->
                val archive = File(record.archivePath)
                val index = OfflinePageIndex.fileFor(archive)
                assertTrue(index.isFile)
                assertTrue(index.setLastModified(1_000_000L))
                val indexModified = index.lastModified()
                val start = SystemClock.elapsedRealtimeNanos()
                val chapter = repository.localChapter(session, IndexFixtureChapter)
                val millis = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                assertEquals(indexModified, index.lastModified())
                assertEquals(repository.inspectOfflineFile(archive, record), chapter)
                Log.i("OfflineInspection", "${file.extension.uppercase(Locale.ROOT)} first indexed localChapter=" +
                    "${format(millis)} ms; index=${index.length()} bytes")
            }
        }
    }

    private fun measure(
        repository: OfflineIssueRepository,
        file: File,
        coverIndex: Int = 0,
        pageName: (Int) -> String
    ): OfflineChapter {
        val record = OfflineIssueRecord(
            serverKey = "inspection-test", chapterId = 1, libraryId = 1, seriesId = 1, volumeId = 1,
            seriesName = "Fixture", issueName = "400 pages", downloadId = 0, archivePath = file.absolutePath
        )
        var lastChapter: OfflineChapter? = null
        val timings = List(5) {
            val start = SystemClock.elapsedRealtimeNanos()
            val chapter = repository.inspectOfflineFile(file, record)
            val millis = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
            assertEquals(PageCount, chapter.pages.size)
            assertEquals(PageCount, chapter.dimensions.size)
            assertEquals(coverIndex, chapter.coverPageIndex)
            chapter.pages.forEachIndexed { index, page ->
                val width = if (isWide(index)) 2400 else 1600
                val height = if (isWide(index)) 1600 else 2400
                val name = pageName(index)
                val dimensions = requireNotNull(chapter.dimensions[index])
                assertEquals(FileDimensionDto(width, height, index, name, isWide(index)), dimensions)
                val expectedPage = if (file.extension == "pdf") {
                    OfflinePage.PdfPage(file.absolutePath, index, width, height)
                } else {
                    OfflinePage.ArchiveEntry(file.absolutePath, name, index)
                }
                assertEquals(expectedPage, page)
            }
            lastChapter = chapter
            millis
        }
        Log.i("OfflineInspection", "${file.extension.uppercase(Locale.ROOT)} ${file.length()} bytes, " +
            "$PageCount pages: median=${format(timings.sorted()[2])} ms; runs=${timings.joinToString(", ", transform = ::format)}")
        return requireNotNull(lastChapter)
    }

    private suspend fun assertRenderSize(page: OfflinePage, width: Int, height: Int) {
        val bitmap = requireNotNull(decodeOfflinePage(page, targetWidth = 380, targetHeight = 560))
        try {
            assertEquals(width, bitmap.width)
            assertEquals(height, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    private fun writeCbz(file: File, images: List<ByteArray>) {
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            for (index in (0 until PageCount).reversed()) {
                zip.entry("pages/${index + 1}.jpg", images[imageIndex(index)], stored = true)
            }
            zip.entry("meta/ComicInfo.xml", "<ComicInfo><Pages><Page Image='37' Type='FrontCover'/></Pages></ComicInfo>".toByteArray())
            zip.entry("unreadable.jpg", "Not an image".toByteArray())
        }
    }

    private fun writeEpub(file: File, images: List<ByteArray>) {
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.entry("mimetype", "application/epub+zip".toByteArray(), stored = true)
            zip.entry("META-INF/container.xml", ("<container><rootfiles>" +
                "<rootfile full-path='OPS/book.opf' media-type='application/oebps-package+xml'/>" +
                "</rootfiles></container>").toByteArray())
            val manifest = (0 until PageCount).joinToString("") {
                "<item id='p$it' href='page$it.xhtml' media-type='application/xhtml+xml'/>" +
                    "<item id='i$it' href='pages/${PageCount - it}.jpg' media-type='image/jpeg'/>"
            }
            val spine = (0 until PageCount).joinToString("") { "<itemref idref='p$it'/>" }
            zip.entry("OPS/book.opf", "<package><manifest>$manifest</manifest><spine>$spine</spine></package>".toByteArray())
            repeat(PageCount) { index ->
                val image = "pages/${PageCount - index}.jpg"
                zip.entry("OPS/page$index.xhtml", ("<html xmlns='http://www.w3.org/1999/xhtml'>" +
                    "<head><title>Page $index</title></head><body><img src='$image'/></body></html>").toByteArray())
                zip.entry("OPS/$image", images[imageIndex(index)], stored = true)
            }
        }
    }

    private fun writePdf(file: File, portrait: Bitmap, landscape: Bitmap) {
        val label = Paint().apply { color = Color.BLACK; textSize = 40f }
        val pdf = PdfDocument()
        try {
            repeat(PageCount) { index ->
                val bitmap = if (isWide(index)) landscape else portrait
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, index + 1).create())
                page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                page.canvas.drawText("Page ${index + 1}", 40f, 65f, label)
                pdf.finishPage(page)
            }
            file.outputStream().buffered().use(pdf::writeTo)
        } finally {
            pdf.close()
        }
    }

    private fun rasterPage(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            val canvas = Canvas(this)
            val paint = Paint()
            for (row in 120 until height - 40 step 32) for (column in 60 until width - 60 step 50) {
                val tone = (row * 7 xor column * 17) and 0xff
                paint.color = Color.rgb(tone, tone, tone)
                canvas.drawRect(column.toFloat(), row.toFloat(), (column + 36).toFloat(), (row + 19).toFloat(), paint)
            }
        }

    private fun Bitmap.jpeg(): ByteArray = ByteArrayOutputStream().also {
        check(compress(Bitmap.CompressFormat.JPEG, 90, it))
    }.toByteArray()

    private fun ZipOutputStream.entry(name: String, bytes: ByteArray, stored: Boolean = false) {
        putNextEntry(ZipEntry(name).apply {
            if (stored) {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                crc = CRC32().apply { update(bytes) }.value
            }
        })
        write(bytes)
        closeEntry()
    }

    private fun isWide(index: Int): Boolean = index % 29 == 28
    private fun imageIndex(index: Int): Int = if (isWide(index)) 1 else 0
    private fun format(millis: Double): String = String.format(Locale.ROOT, "%.2f", millis)

    private companion object {
        const val PageCount = 400
    }
}
