package li.mof.kamigura.reader

import android.content.Context
import coil.ImageLoader
import li.mof.kamigura.FileDimensionDto
import li.mof.kamigura.reader.internal.ReaderInvertCacheKey
import li.mof.kamigura.reader.internal.ReaderPrefetchSize
import li.mof.kamigura.reader.internal.ReaderPrefetchTarget
import li.mof.kamigura.reader.internal.preAnalyzeReaderPages
import li.mof.kamigura.reader.internal.prefetchReaderPages
import li.mof.kamigura.reader.internal.readerEstimatedDecodeBytes
import li.mof.kamigura.reader.internal.readerPrefetchMemoryPlan

internal fun buildReaderPrefetchTargets(
    indices: List<Int>,
    pageDimensions: Map<Int, FileDimensionDto>,
    memoryCacheMaxBytes: Long,
    pageModel: (Int) -> Any?,
    forceMemory: Boolean = false,
    sizeForPage: (Int) -> ReaderPrefetchSize
): List<ReaderPrefetchTarget> {
    val candidates = indices.mapNotNull { page ->
        val model = pageModel(page) as? String ?: return@mapNotNull null
        val size = sizeForPage(page)
        page to ReaderPrefetchTarget(model, size.width, size.height)
    }
    if (forceMemory) return candidates.map { it.second }

    val estimates = candidates.map { (page, target) ->
        readerEstimatedDecodeBytes(page, pageDimensions, target.targetWidth, target.targetHeight)
    }
    val plan = readerPrefetchMemoryPlan(estimates, memoryCacheMaxBytes)
    return candidates.mapIndexedNotNull { index, (_, target) -> target.takeIf { plan[index] } }
}

internal suspend fun prefetchReaderTargets(
    context: Context,
    imageLoader: ImageLoader,
    targets: List<ReaderPrefetchTarget>,
    whiteThreshold: Float,
    invertDecisionCache: MutableMap<ReaderInvertCacheKey, Boolean>,
    smartInvertEnabled: () -> Boolean
) {
    prefetchReaderPages(context, imageLoader, targets)
    if (smartInvertEnabled()) {
        preAnalyzeReaderPages(context, imageLoader, targets.map { it.model }.distinct(), whiteThreshold, invertDecisionCache)
    }
}
