package li.mof.kamigura

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import li.mof.kamigura.download.OfflineChapter
import li.mof.kamigura.download.OfflineDownloadStatus
import li.mof.kamigura.download.OfflineIssueRecord
import li.mof.kamigura.download.OfflineIssueRepository
import li.mof.kamigura.download.OfflinePage
import li.mof.kamigura.download.OfflinePageIndex
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflinePageIndexTest {
    private val repository = OfflineIssueRepository(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun readyDownloadsSaveAllThreeFormatsAndReopenWithoutRewriting() = runBlocking {
        for (payload in listOf(cbz("a"), epubFixture(), pdf())) {
            EpubDownloadServer(payload).use { server ->
                repository.withDownloadedIndexFixture(server) { session, record ->
                    val archive = File(record.archivePath)
                    val index = OfflinePageIndex.fileFor(archive)
                    val expected = repository.inspectOfflineFile(archive, record)
                    assertTrue(index.isFile)
                    assertTrue(index.setLastModified(1_000_000L))
                    val savedTime = index.lastModified()
                    assertEquals(expected, repository.localChapter(session, IndexFixtureChapter))
                    assertEquals(savedTime, index.lastModified())
                }
            }
        }
    }

    @Test fun missingCorruptAndUnknownVersionIndexesAreRebuilt() = runBlocking {
        EpubDownloadServer(cbz("a")).use { server ->
            repository.withDownloadedIndexFixture(server) { session, record ->
                val archive = File(record.archivePath)
                val index = OfflinePageIndex.fileFor(archive)
                val expected = repository.inspectOfflineFile(archive, record)
                val damage = listOf<(File) -> Unit>(
                    { assertTrue(it.delete()) },
                    { it.writeText("{invalid") },
                    { it.writeText(JSONObject(it.readText()).put("version", 999).toString()) }
                )
                for (invalidate in damage) {
                    invalidate(index)
                    assertNull(OfflinePageIndex.read(archive, record))
                    assertEquals(expected, repository.localChapter(session, IndexFixtureChapter))
                    assertEquals(expected, OfflinePageIndex.read(archive, record))
                }
            }
        }
    }

    @Test fun lengthChangeRefreshesTheIndexEvenWithTheSameTimestamp() = runBlocking {
        checkReplacement(lengthChanged = true)
    }

    @Test fun timestampChangeRefreshesTheIndexEvenWithTheSameLength() = runBlocking {
        checkReplacement(lengthChanged = false)
    }

    @Test fun damageFailsInsteadOfServingCachedPages() = runBlocking {
        EpubDownloadServer(cbz("a")).use { server ->
            repository.withDownloadedIndexFixture(server) { session, record ->
                File(record.archivePath).writeText("Not an archive")
                assertNull(repository.localChapter(session, IndexFixtureChapter))
                assertEquals(OfflineDownloadStatus.Failed, repository.observe(session, IndexFixtureChapter).first()?.status)
            }
        }
    }

    @Test fun removalDeletesTheIndexAndRedownloadWritesTheReplacement() = runBlocking {
        EpubDownloadServer(cbz("a")).use { server ->
            repository.withDownloadedIndexFixture(server) { session, record ->
                val archive = File(record.archivePath)
                val index = OfflinePageIndex.fileFor(archive)
                assertTrue(index.isFile)
                repository.saveLocalProgress(session, IndexFixtureChapter, 1)
                repository.remove(session, IndexFixtureChapter)
                assertFalse(archive.exists())
                assertFalse(index.exists())
                assertEquals(OfflineDownloadStatus.Removed, repository.observe(session, IndexFixtureChapter).first()?.status)

                server.body = cbz("b")
                val replacement = repository.downloadIndexFixture(session)
                assertEquals(archive.absolutePath, replacement.archivePath)
                assertTrue(index.isFile)
                assertEquals("b-2.png", repository.localChapter(session, IndexFixtureChapter)?.firstEntry())
            }
        }
    }

    private suspend fun checkReplacement(lengthChanged: Boolean) {
        EpubDownloadServer(cbz("a")).use { server ->
            repository.withDownloadedIndexFixture(server) { session, record ->
                val archive = File(record.archivePath)
                val oldLength = archive.length()
                val oldModified = archive.lastModified()
                archive.writeBytes(cbz("b", if (lengthChanged) "A longer archive comment" else ""))
                assertTrue(archive.setLastModified(if (lengthChanged) oldModified else oldModified + 2_000L))
                assertEquals(lengthChanged, archive.length() != oldLength)
                assertEquals(!lengthChanged, archive.lastModified() != oldModified)
                assertNull(OfflinePageIndex.read(archive, record))
                val chapter = requireNotNull(repository.localChapter(session, IndexFixtureChapter))
                assertEquals("b-2.png", chapter.firstEntry())
                assertEquals(chapter, OfflinePageIndex.read(archive, record))
            }
        }
    }

    private fun OfflineChapter.firstEntry(): String =
        (pages.first() as OfflinePage.ArchiveEntry).entryName

    private fun cbz(prefix: String, comment: String = ""): ByteArray {
        fun image(width: Int, height: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            return try {
                bitmap.eraseColor(Color.WHITE)
                ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.setComment(comment)
                for ((name, contents) in listOf(
                    "$prefix-10.png" to image(160, 100),
                    "$prefix-2.png" to image(100, 160),
                    "ComicInfo.xml" to "<ComicInfo><Pages><Page Image='1' Type='FrontCover'/></Pages></ComicInfo>".toByteArray()
                )) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(contents)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
    }

    private fun pdf(): ByteArray {
        val pdf = PdfDocument()
        try {
            for ((index, size) in listOf(100 to 160, 160 to 100).withIndex()) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(size.first, size.second, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                pdf.finishPage(page)
            }
            return ByteArrayOutputStream().also(pdf::writeTo).toByteArray()
        } finally {
            pdf.close()
        }
    }
}

internal const val IndexFixtureChapter = 1

internal suspend fun OfflineIssueRepository.withDownloadedIndexFixture(
    server: EpubDownloadServer,
    expectedPageCount: Int? = null,
    block: suspend (KavitaSession, OfflineIssueRecord) -> Unit
) {
    val session = KavitaSession(baseUrl = server.baseUrl)
    try {
        block(session, downloadIndexFixture(session, expectedPageCount))
    } finally {
        observe(session, IndexFixtureChapter).first()?.let {
            markProgressSynced(session, IndexFixtureChapter, it.localPage, markedRead = true, markedUnread = true)
        }
        remove(session, IndexFixtureChapter)
    }
}

private suspend fun OfflineIssueRepository.downloadIndexFixture(
    session: KavitaSession,
    expectedPageCount: Int? = null
): OfflineIssueRecord {
    enqueue(session, 1, 1, 1, IndexFixtureChapter, "Index fixture", "Issue 1", expectedPageCount = expectedPageCount)
    return withTimeout(30_000) {
        var record = reconcile(session, IndexFixtureChapter)
        while (record?.status in listOf(null, OfflineDownloadStatus.Queued, OfflineDownloadStatus.Downloading)) {
            delay(100)
            record = reconcile(session, IndexFixtureChapter)
        }
        requireNotNull(record).also { assertEquals(it.errorMessage, OfflineDownloadStatus.Ready, it.status) }
    }
}
