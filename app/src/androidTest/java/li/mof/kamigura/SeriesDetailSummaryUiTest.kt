package li.mof.kamigura

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.lang.reflect.Proxy
import li.mof.kamigura.library.SearchSeriesTarget
import li.mof.kamigura.series.internal.SeriesDetailSummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeriesDetailSummaryUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun chipsKeepGenreAndTagDuplicatesButOnlyTheFirstValidCreditForEachPerson() {
        val api = Proxy.newProxyInstance(KavitaApi::class.java.classLoader, arrayOf(KavitaApi::class.java)) {
            _, method, _ -> error("Unexpected API call: ${method.name}")
        } as KavitaApi
        val metadata = SeriesMetadataDto(
            writers = listOf(PersonDto(1, " Writer "), PersonDto(2, " ")),
            coverArtists = listOf(PersonDto(1, "Duplicate writer"), PersonDto(2, " Artist ")),
            genres = listOf(GenreTagDto(3, " Adventure "), GenreTagDto(3, " Alternate genre "), GenreTagDto(title = "No genre ID")),
            tags = listOf(TagDto(4, " Short "), TagDto(4, " Alternate tag "), TagDto(title = "No tag ID"))
        )
        val opened = mutableListOf<Triple<SearchSeriesTarget, Int, String>>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SeriesDetailSummary(
                        series = SeriesDto(id = 1, name = "Fixture series"),
                        metadata = metadata,
                        continueChapter = null,
                        chapterCards = emptyList(),
                        volumeCount = 0,
                        session = KavitaSession(),
                        api = api,
                        isAdmin = false,
                        onOpenFilteredSeries = { target, id, name -> opened += Triple(target, id, name) },
                        onPick = { _, _ -> },
                        onMessage = {},
                        onProgressChanged = {}
                    )
                }
            }
        }

        compose.onNodeWithText("Duplicate writer").assertDoesNotExist()
        compose.onNodeWithText("No genre ID").assertDoesNotExist()
        compose.onNodeWithText("No tag ID").assertDoesNotExist()
        val expected = listOf(
            Triple(SearchSeriesTarget.Person, 1, "Writer"),
            Triple(SearchSeriesTarget.Person, 2, "Artist"),
            Triple(SearchSeriesTarget.Genre, 3, "Adventure"),
            Triple(SearchSeriesTarget.Genre, 3, "Alternate genre"),
            Triple(SearchSeriesTarget.Tag, 4, "Short"),
            Triple(SearchSeriesTarget.Tag, 4, "Alternate tag")
        )
        expected.forEach { (_, _, name) -> compose.onNodeWithText(name).performScrollTo().performClick() }
        compose.runOnIdle { assertEquals(expected, opened) }
    }
}
