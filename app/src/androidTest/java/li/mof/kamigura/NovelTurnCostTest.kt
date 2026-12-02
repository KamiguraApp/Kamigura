package li.mof.kamigura

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import li.mof.kamigura.reader.novel.NovelPageView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NovelTurnCostTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun everyScreenOfALongSectionMatchesTheOriginalSearch() {
        lateinit var view: NovelPageView
        var ready = false
        compose.setContent {
            AndroidView(factory = { context ->
                NovelPageView(context).also { view = it; it.onPosition = { ready = true } }
            }, modifier = Modifier.fillMaxSize())
        }
        val oracle = turnOracle()
        try {
            val timedFixtures = setOf("prose", "mixed")
            val indexedFixtures = timedFixtures + "unknown"
            val fallbackFixtures = listOf("fallback", "fixed", "sticky", "content-visibility", "style-selector")
            for (vertical in listOf(false, true)) for (fixture in indexedFixtures + fallbackFixtures) {
                compose.runOnIdle {
                    ready = false
                    view.open(fragment(fixture, vertical), "http://127.0.0.1", 1, null, false, vertical)
                }
                compose.waitUntil(20_000) { ready }
                val report = JSONObject(js(view, "($oracle)($vertical, ${fixture != "prose"})"))
                val label = "$fixture vertical=$vertical"
                assertFalse("$label: ${report.optJSONObject("mismatch")}", report.has("mismatch"))
                assertEquals("$label: turn index activation", fixture in indexedFixtures, report.getBoolean("indexed"))
                assertTrue("$label: expected a multipage section", report.getInt("count") > 1)
                if (fixture !in timedFixtures) continue
                assertTrue("$label: not enough screens for three windows", report.getInt("count") >= 31)
                val timings = report.getJSONArray("timings")
                assertEquals(report.getInt("count") - 1, timings.length())
                Log.i("NovelTurnCost", "$label ${report.getString("viewport")} ${report.getInt("count")} screens, " +
                    "turn ms (median of 10): start=${timings.medianAt(0)} middle=${timings.medianAt((timings.length() - 10) / 2)} " +
                    "end=${timings.medianAt(timings.length() - 10)}")
            }
        } finally {
            compose.runOnIdle { view.dispose() }
        }
    }

    @Test fun aPendingCssBackgroundFallsBackThenEnablesTheIndexWithoutReflow() {
        val release = CountDownLatch(1)
        val oracle = turnOracle()
        ReaderServer(3, imageResponseGate = { release }).use { server ->
            lateinit var view: NovelPageView
            var ready = false
            compose.setContent {
                AndroidView(factory = { context ->
                    NovelPageView(context).also {
                        view = it
                        it.onPosition = { ready = true }
                        it.open(fragment("css-image", false), server.baseUrl, 1, null, false, false)
                    }
                }, modifier = Modifier.fillMaxSize())
            }
            try {
                compose.waitUntil(20_000) { ready && server.requests.any { it.path?.endsWith("/book-resources") == true } }
                val pending = JSONObject(js(view, "($oracle)(false, true)"))
                assertFalse(pending.toString(), pending.has("mismatch"))
                assertFalse(pending.getBoolean("indexed"))
                js(view, "window.novelReader.turn(1)")
                release.countDown()
                compose.waitUntil(15_000) { js(view, "document.readyState === 'complete'") == "true" }
                assertEquals(0, JSONObject(js(view, "window.novelReader.turn(-1)")).getInt("screen"))
                val settled = JSONObject(js(view, "($oracle)(false, true, true)"))
                assertFalse(settled.toString(), settled.has("mismatch"))
                assertTrue(settled.toString(), settled.getBoolean("indexed"))
                assertEquals(pending.getInt("count"), settled.getInt("count"))
            } finally {
                release.countDown()
                compose.runOnIdle { view.dispose() }
            }
        }
    }

    private fun turnOracle() = InstrumentationRegistry.getInstrumentation().context.assets.open("novel-turn-oracle.js")
        .bufferedReader().use { it.readText() }

    private fun js(view: NovelPageView, script: String): String {
        val done = CountDownLatch(1)
        var result: String? = null
        compose.runOnIdle { view.evaluateJavascript(script) { result = it; done.countDown() } }
        assertTrue("Missing WebView result", done.await(90, TimeUnit.SECONDS))
        return requireNotNull(result)
    }

    private fun JSONArray.medianAt(start: Int): String {
        val samples = (start until start + 10).map(::getDouble).sorted()
        return String.format(Locale.ROOT, "%.2f", (samples[4] + samples[5]) / 2)
    }

    private fun fragment(fixture: String, vertical: Boolean) = buildString {
        append(if (fixture == "mixed") "<div data-edition='sample' style='position:relative'>" else "<div data-edition='sample'>")
        append("""
            <style>
            @namespace epub url("http://www.idpf.org/2007/ops");
            @page :left { margin: 14mm; @top-center { content: "Print header"; } }
            @media screen and (min-width: 100px) {
                .book-content [data-edition="sample"] > p:nth-child(odd) { padding-inline-start: 1px; }
            }
            @supports (text-orientation: mixed) {
                .book-content [data-edition~="sample"] > p:first-of-type { letter-spacing: 0.02em; }
            }
            .book-content a:link, .book-content a:visited, .book-content a:hover,
            .book-content a:focus, .book-content a:active { color: blue; text-decoration: underline; }
            </style>
        """.trimIndent())
        when (fixture) {
            "fixed" -> append("<style>.book-content #p0 { position: fixed; top: 40px; left: 40px; }</style>")
            "sticky" -> append("<style>.book-content #p0 { position: sticky; top: 40px; left: 40px; }</style>")
            "content-visibility" -> append("<style>.book-content #p0 { content-visibility: auto; }</style>")
            "style-selector" -> append("<style>.book-content[style*='translate'] #p0 { display: none; }</style>")
            "css-image" -> append("<style>.book-content .guard { background-image: url('/api/Book/1/book-resources'); }</style>")
            "unknown" -> append("<style>@layer guard { .book-content .guard { color: blue; } }</style>")
        }
        if (fixture == "mixed") {
            val coordinates = if (vertical) "left:40px;top:16040px" else "left:12840px;top:40px"
            append("<aside style='position:absolute;$coordinates'>Out-of-flow text much later than its DOM position.</aside>")
            append("<p style='display:none'>Hidden text still takes an index.</p>")
            append("<p class='visually-hidden'>Excluded from indexing.</p>")
            append("<p style='visibility:hidden'>Invisible ink still has client rects.</p>")
        } else if (fixture == "fallback") {
            append("<aside style='position:absolute;left:5%;top:5%'>Positioned outside the book's flow.</aside>")
        }
        // Ruby supplies multiple text nodes while keeping the section close to 63,000 characters.
        repeat(if (fixture == "prose" || fixture == "mixed") 1850 else 100) { i ->
            if (fixture == "mixed" && i % 150 == 0) {
                append("<svg style='float:left' width='60' height='120' viewBox='0 0 60 120'><rect width='60' height='120'/></svg>")
                append("<span style='float:right'>Floating text at $i.</span>")
                append("<p><span style='display:none'>Hidden</span><em>Inline replacement text.</em></p>")
            }
            if (fixture == "mixed" && i % 480 == 60) {
                append("<p id='split-$i'>${"Spanning paragraph with normal wrapping. ".repeat(220)}</p>")
            }
            append("<p id='p$i' class='guard'>")
            if (i % 5 == 0) append("<ruby>Reading<rt>ruby</rt></ruby>") else append("Reading")
            if (i % 20 == 0) append(" across a <a href='#p0'>printed page</a> $i.</p>")
            else append(" across a printed page $i.</p>")
        }
        append("</div>")
    }
}
