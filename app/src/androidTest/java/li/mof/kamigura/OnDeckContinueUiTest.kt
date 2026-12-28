package li.mof.kamigura

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import li.mof.kamigura.ui.theme.KamiguraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class OnDeckContinueUiTest {
    // Queue async effects until the Compose clock advances them on the UI thread.
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val settings get() = AppSettingsStore(instrumentation.targetContext)

    @Test fun switchAppearsInCommonAndPersists() = withHome(enabled = false) {
        assertFalse(CommonReaderSettings().continueReadingFromOnDeck)
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithText("Reader").performClick()
        compose.onNodeWithText("Common").assertIsDisplayed()
        compose.onNodeWithText(SettingTitle).assertIsDisplayed()
        val toggle = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))[3]
        toggle.assertIsOff().performClick()
        compose.waitUntil(5_000) { runBlocking { settings.flow.first().reader.common.continueReadingFromOnDeck } }
        toggle.assertIsOn()
        capture("reader-settings.png")
        pressBack()
        pressBack()
        poster().performClick()
        awaitReaderMenu(it)
    }

    @Test fun optionOffOpensSeriesFromBothOnDeckSurfaces() = withHome(enabled = false) { server ->
        poster().performClick()
        awaitSeries()
        pressBack()
        awaitHome()
        openOnDeckList()
        poster().performClick()
        awaitSeries()
        assertEquals(2, server.requestCount("/api/Reader/continue-point"))
        assertEquals(0, server.requestCount("/api/Reader/chapter-info"))
        assertTrue(server.requests.indexOfFirst { it.path == "/api/Series/1" } <
            server.requests.indexOfFirst { it.path == "/api/Reader/continue-point" })
    }

    @Test fun fullListOpensSavedPageAndReaderButtonReturnsThroughSeries() = withHome { server ->
        openOnDeckList()
        poster().performClick()
        awaitReaderMenu(server)
        compose.onNodeWithContentDescription("Back to series").performClick()
        awaitSeries()
        pressBack()
        awaitPoster()
        compose.onNodeWithText("On Deck").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    @Test fun doubleTapShowsLoadingOnceAndSystemBackReturnsThroughSeriesToHome() {
        val release = CountDownLatch(1)
        withHome(continuePoint = {
            release.await(15, TimeUnit.SECONDS)
            ValidChapter
        }) { server ->
            try {
                poster().performClick()
                poster().performClick()
                awaitLoading()
                awaitLookup(server)
                assertEquals(1, server.requestCount("/api/Reader/continue-point"))
                capture("on-deck-loading.png", poster())
            } finally {
                release.countDown()
            }
            awaitReaderMenu(server)
            assertEquals(1, server.requestCount("/api/Reader/continue-point"))
            compose.onNodeWithContentDescription("Close menu").performClick()
            pressBack()
            awaitSeries()
            pressBack()
            awaitHome()
        }
    }

    @Test fun failedLookupFallsBackToSeries() = withHome(continuePoint = { 500 to "{}" }) { server ->
        poster().performClick()
        awaitSeries()
        assertEquals(2, server.requestCount("/api/Reader/continue-point"))
        assertEquals(0, server.requestCount("/api/Reader/chapter-info"))
    }

    @Test fun unusableChapterFallsBackToSeries() = withHome(continuePoint = { 200 to """{"id":0}""" }) { server ->
        poster().performClick()
        awaitSeries()
        assertEquals(2, server.requestCount("/api/Reader/continue-point"))
        assertEquals(0, server.requestCount("/api/Reader/chapter-info"))
    }

    @Test fun leavingForSettingsCancelsPendingLookup() = cancelPending {
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithText("Server (Kavita)").assertIsDisplayed()
    }

    @Test fun leavingForAnotherHomeTabCancelsPendingLookup() = cancelPending {
        compose.onNodeWithContentDescription("Libraries").performClick()
        compose.onNodeWithText("Fixture library").assertIsDisplayed()
    }

    @Test fun recentlyUpdatedStillOpensSeriesWithOptionOn() = withHome { server ->
        compose.onNodeWithContentDescription("Open Recently Updated Series").performClick()
        val updatedPoster = hasText("Recently updated book") and hasClickAction()
        compose.waitUntil(10_000) { compose.onAllNodes(updatedPoster).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(updatedPoster).performClick()
        awaitSeries()
        assertEquals(1, server.requestCount("/api/Reader/continue-point"))
        assertEquals(0, server.requestCount("/api/Reader/chapter-info"))
    }

    private fun cancelPending(leave: () -> Unit) {
        val release = CountDownLatch(1)
        withHome(continuePoint = {
            release.await(15, TimeUnit.SECONDS)
            ValidChapter
        }) { server ->
            poster().performClick()
            try {
                awaitLoading()
                awaitLookup(server)
                leave()
            } finally {
                release.countDown()
            }
            pressBack()
            awaitHome()
            compose.onNodeWithContentDescription(LoadingDescription).assertDoesNotExist()
            assertEquals(0, server.requestCount("/api/Reader/chapter-info"))
        }
    }

    private fun withHome(
        enabled: Boolean = true,
        continuePoint: () -> Pair<Int, String> = { ValidChapter },
        test: (ReaderServer) -> Unit
    ) {
        val original = runBlocking { settings.flow.first().reader.common.continueReadingFromOnDeck }
        try {
            runBlocking { settings.setContinueReadingFromOnDeck(enabled) }
            ReaderServer(format = 1, initialImageProgress = 3, responseOverride = { uri ->
                when (uri.path) {
                    "/api/Library/libraries" -> 200 to """[{"id":1,"name":"Fixture library"}]"""
                    "/api/Series/1" -> 200 to SeriesJson
                    "/api/Series/on-deck" -> 200 to "[$SeriesJson]"
                    "/api/Series/recently-added-v2", "/api/want-to-read/v2", "/api/Series/all-v2" -> 200 to "[]"
                    "/api/Series/recently-updated-series" -> 200 to
                        """[{"seriesId":1,"seriesName":"Recently updated book","libraryId":1}]"""
                    "/api/Series/volumes" -> 200 to
                        """[{"id":1,"chapters":[{"id":1,"title":"First","pages":6},${ValidChapter.second}]}]"""
                    "/api/Reader/continue-point" -> continuePoint()
                    else -> null
                }
            }).use { server ->
                val sessions = KavitaSessionStore(instrumentation.targetContext).apply {
                    useTransient(KavitaSession(baseUrl = server.baseUrl, jwt = "local-fixture"))
                }
                compose.setContent { KamiguraTheme { AppRoot(sessions, settings) } }
                awaitHome()
                test(server)
            }
        } finally {
            runBlocking { settings.setContinueReadingFromOnDeck(original) }
        }
    }

    private fun openOnDeckList() {
        compose.onNodeWithContentDescription("Open On Deck").performClick()
        awaitPoster()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    private fun awaitHome() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("Open On Deck").fetchSemanticsNodes().isNotEmpty()
        }
        awaitPoster()
    }

    private fun poster() = compose.onNode(hasText(SeriesName) and hasClickAction())

    private fun awaitPoster() = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(SeriesName) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitLoading() = compose.onNodeWithContentDescription(LoadingDescription).assertIsDisplayed()

    private fun awaitLookup(server: ReaderServer) = compose.waitUntil(5_000) {
        server.requestCount("/api/Reader/continue-point") > 0
    }

    private fun awaitSeries() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Continue Reading").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(SeriesName).assertIsDisplayed()
    }

    private fun awaitReaderMenu(server: ReaderServer) {
        compose.waitUntil(10_000) {
            server.requests.any { it.path == "/api/Reader/image" && it.getQueryParameter("chapterId") == "2" }
        }
        compose.onRoot().performTouchInput { click(Offset(width / 2f, height * 0.2f)) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Back to series").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("4 / 6", substring = true).assertIsDisplayed()
    }

    private fun capture(name: String, node: SemanticsNodeInteraction = compose.onRoot()) {
        if (InstrumentationRegistry.getArguments().getString("onDeckScreenshots") != "true") return
        val screenshot = node.captureToImage().asAndroidBitmap()
        try {
            File(instrumentation.targetContext.filesDir, name).outputStream().use {
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screenshot.recycle()
        }
    }

    private fun ReaderServer.requestCount(path: String) = requests.count { it.path == path }

    private companion object {
        const val SeriesName = "On Deck / Test Book"
        const val SeriesJson = """{"id":1,"name":"$SeriesName","libraryId":1,"format":1,"pages":12,"pagesRead":3}"""
        const val SettingTitle = "Continue reading from On Deck"
        const val LoadingDescription = "Looking up reading progress"
        val ValidChapter = 200 to """{"id":2,"title":"Second","volumeId":1,"pages":6,"pagesRead":3}"""
    }
}
