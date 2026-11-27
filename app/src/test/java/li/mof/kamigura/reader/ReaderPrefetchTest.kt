package li.mof.kamigura.reader

import li.mof.kamigura.FileDimensionDto
import li.mof.kamigura.reader.internal.ReaderPrefetchTarget
import li.mof.kamigura.reader.internal.readerPagedPrefetchSize
import li.mof.kamigura.reader.internal.readerVerticalPrefetchSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderPrefetchTest {
    @Test fun pagedTargetsUseSlotSizeAndStopAtTheFirstPageThatDoesNotFit() {
        val dimensions = mapOf(
            3 to FileDimensionDto(width = 100, height = 150),
            1 to FileDimensionDto(width = 100, height = 100),
            4 to FileDimensionDto(width = 900, height = 2000),
            2 to FileDimensionDto(width = 10, height = 10)
        )
        val targets = buildReaderPrefetchTargets(
            indices = listOf(3, 1, 4, 2),
            pageDimensions = dimensions,
            memoryCacheMaxBytes = 150_000L,
            pageModel = { "page/$it" }
        ) { page -> readerPagedPrefetchSize(page, 8, false, dimensions, 1200f, 900f) }

        assertEquals(
            listOf(ReaderPrefetchTarget("page/3", 600, 900), ReaderPrefetchTarget("page/1", 600, 900)),
            targets
        )
    }

    @Test fun verticalTargetsUseFullWidthAndEachPagesAspectRatio() {
        val dimensions = mapOf(
            2 to FileDimensionDto(width = 600, height = 1200),
            0 to FileDimensionDto(width = 400, height = 300)
        )
        val targets = buildReaderPrefetchTargets(
            indices = listOf(2, 0, 3),
            pageDimensions = dimensions,
            memoryCacheMaxBytes = 20_000_000L,
            pageModel = { "page/$it" }
        ) { page -> readerVerticalPrefetchSize(page, dimensions, 1200f, 1.5f) }

        assertEquals(
            listOf(
                ReaderPrefetchTarget("page/2", 1200, 2400),
                ReaderPrefetchTarget("page/0", 1200, 900),
                ReaderPrefetchTarget("page/3", 1200, 800)
            ),
            targets
        )
    }

    @Test fun forcedTransitionTargetsBypassTheBudgetButSkipUnusableModels() {
        val dimensions = mapOf(6 to FileDimensionDto(width = 1600, height = 900, isWide = true))
        val targets = buildReaderPrefetchTargets(
            indices = listOf(6, 2, 1, 3),
            pageDimensions = dimensions,
            memoryCacheMaxBytes = 0L,
            pageModel = { page ->
                when (page) {
                    2 -> 2
                    3 -> null
                    else -> "page/$page"
                }
            },
            forceMemory = true
        ) { page ->
            check(page == 6 || page == 1)
            readerPagedPrefetchSize(page, 8, false, dimensions, 1200f, 900f)
        }

        assertEquals(
            listOf(ReaderPrefetchTarget("page/6", 1200, 900), ReaderPrefetchTarget("page/1", 600, 900)),
            targets
        )
    }
}
