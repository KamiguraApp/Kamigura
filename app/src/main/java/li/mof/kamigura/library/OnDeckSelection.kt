package li.mof.kamigura.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import li.mof.kamigura.ChapterDto
import li.mof.kamigura.KamiguraLog
import li.mof.kamigura.KavitaApi
import li.mof.kamigura.SeriesDto
import li.mof.kamigura.runCatchingCancellable

@Composable
internal fun rememberOnDeckSelection(api: KavitaApi?, enabled: Boolean): OnDeckSelection {
    val scope = rememberCoroutineScope()
    val selection = remember(api, enabled) { OnDeckSelection(scope, api.takeIf { enabled }) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, selection) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) selection.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            selection.cancel()
        }
    }
    return selection
}

internal class OnDeckSelection(private val scope: CoroutineScope, private val api: KavitaApi?) {
    var openingSeriesId by mutableStateOf<Int?>(null)
        private set
    private var lookup: Job? = null

    fun open(series: SeriesDto, onSeries: (SeriesDto) -> Unit, onReader: (SeriesDto, ChapterDto) -> Unit) {
        if (openingSeriesId != null) return
        if (api == null) {
            onSeries(series)
            return
        }
        openingSeriesId = series.id
        lookup = scope.launch {
            try {
                val chapter = runCatchingCancellable { api.continuePoint(series.id) }
                    .onFailure { KamiguraLog.w("Could not load continue point for series ${series.id}.", it) }
                    .getOrNull()
                ensureActive()
                if (chapter != null && chapter.id > 0 && (chapter.volumeId ?: 0) > 0 &&
                    (chapter.pages == null || chapter.pages > 0)
                ) {
                    onReader(series, chapter)
                } else {
                    onSeries(series)
                }
            } finally {
                if (isActive) openingSeriesId = null
            }
        }
    }

    fun cancel() {
        lookup?.cancel()
        lookup = null
        openingSeriesId = null
    }
}
