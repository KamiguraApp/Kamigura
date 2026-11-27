package li.mof.kamigura.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.IntState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import eu.wewox.pagecurl.ExperimentalPageCurlApi
import eu.wewox.pagecurl.config.PageCurlConfig
import eu.wewox.pagecurl.page.PageCurl
import eu.wewox.pagecurl.page.PageCurlState
import li.mof.kamigura.reader.internal.LocalReaderImageZoomMotion
import li.mof.kamigura.reader.internal.ReaderImageZoomMotion
import li.mof.kamigura.reader.internal.ReaderPageInputs
import li.mof.kamigura.reader.internal.ReaderPageView
import li.mof.kamigura.reader.internal.ReaderZoomPanState
import li.mof.kamigura.reader.internal.pageIsWide

private const val ReaderSpreadCurlVisualPageCount = 3

@OptIn(ExperimentalPageCurlApi::class)
@Composable
internal fun ReaderPagedSurface(
    inputs: ReaderPageInputs,
    pageState: IntState,
    portrait: Boolean,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    nextPageTurnStep: Int,
    usePortraitCurl: Boolean,
    useSpreadCurl: Boolean,
    portraitCurlState: PageCurlState,
    spreadCurlState: PageCurlState,
    portraitCurlConfig: PageCurlConfig,
    spreadCurlConfig: PageCurlConfig,
    turnState: ReaderTurnState,
    animateTransitions: Boolean,
    zoomPanState: State<ReaderZoomPanState>,
    totalZoomScale: Float,
    zoomPanEnabled: Boolean,
    zoomTurnLandingOffsetX: (ReaderTurnDirection) -> Float,
    readerPageBackground: Color,
    curlBackPageColor: Color
) {
    val page by pageState
    val zoomPan by zoomPanState
    val pages = inputs.pageCount
    val pageDimensions = inputs.pageDimensions
    val rtl = inputs.rightToLeft
    val density = LocalDensity.current
    val transition = turnState.activeTransition
    val transitionVisible = transition != null && animateTransitions

    CompositionLocalProvider(
        LocalReaderImageZoomMotion provides ReaderImageZoomMotion(totalZoomScale, zoomPan.offsetX, zoomPan.offsetY, transition)
    ) {
        // Keep PageCurl mounted whenever the curl mode is active (not just during a
        // turn): the neighbour pages it composes at rest are exactly the images the
        // next turn needs, so the gesture starts warm instead of kicking off image
        // loads on its first frame. Slide transitions (shift, boundary fallbacks) draw
        // on top of it rather than unmounting it — the remount recomposition is what
        // made the images thrash.
        if (usePortraitCurl) {
            val curlMirror = if (rtl) -1f else 1f
            PageCurl(
                count = pages,
                state = portraitCurlState,
                config = portraitCurlConfig,
                interactionsEnabled = false,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = curlMirror
                    }
            ) { cursor ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = curlMirror
                        }
                ) {
                    ReaderPageView(
                        inputs = inputs,
                        cursor = cursor,
                        portrait = portrait,
                        pageBackground = curlBackPageColor,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        } else if (useSpreadCurl) {
            val curlMirror = if (rtl) -1f else 1f
            // During a turn the under/flap pages come from the in-flight target; at rest
            // they pre-render the forward target spread (the likely next turn), which
            // warms its images while the reader sits on the current spread.
            val forwardRestTargetPage =
                readerTurnTargetPage(page, pages, ReaderTurnDirection.Next, nextPageTurnStep, false) ?: page
            val underPage = turnState.activeCurlTargetPage ?: forwardRestTargetPage
            PageCurl(
                count = ReaderSpreadCurlVisualPageCount,
                state = spreadCurlState,
                config = spreadCurlConfig,
                interactionsEnabled = false,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = curlMirror
                    },
                backContent = { _, forward ->
                    val targetIsWide = pageDimensions.pageIsWide(underPage)
                    val backPage = readerSpreadCurlBackPageIndex(
                        targetPage = underPage,
                        pageCount = pages,
                        direction = if (forward) ReaderTurnDirection.Next else ReaderTurnDirection.Previous,
                        targetIsWide = targetIsWide
                    )
                    if (targetIsWide) {
                        // A wide page lands spanning the whole spread, so its back-face
                        // content is laid out full width; the fold clip reveals the near
                        // half of the artwork as the leaf turns.
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = curlMirror
                                }
                        ) {
                            ReaderPageView(
                                inputs = inputs,
                                cursor = backPage,
                                portrait = false,
                                pageBackground = curlBackPageColor,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    } else {
                        val backPageAlignment = if (forward == rtl) {
                            Alignment.CenterStart
                        } else {
                            Alignment.CenterEnd
                        }
                        Box(Modifier.fillMaxSize()) {
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(0.5f)
                                    .align(if (forward) Alignment.CenterStart else Alignment.CenterEnd)
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            scaleX = curlMirror
                                        }
                                ) {
                                    ReaderPageView(
                                        inputs = inputs,
                                        cursor = backPage,
                                        portrait = true,
                                        pageBackground = curlBackPageColor,
                                        singlePageAlignmentOverride = backPageAlignment,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                        }
                    }
                }
            ) { cursor ->
                val renderPage = if (cursor != spreadCurlState.current) {
                    underPage
                } else {
                    page
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = curlMirror
                        }
                ) {
                    ReaderPageView(
                        inputs = inputs,
                        cursor = renderPage,
                        portrait = portrait,
                        pageBackground = curlBackPageColor,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        } else if (!transitionVisible) {
            ReaderPageView(
                inputs = inputs,
                cursor = page,
                portrait = portrait,
                pageBackground = readerPageBackground,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = zoomPan.offsetX
                        translationY = zoomPan.offsetY
                        scaleX = totalZoomScale
                        scaleY = totalZoomScale
                    }
            )
        }
        // The slide transition draws on top of whichever base is composed (a mounted
        // curl or nothing), fully covering it with its two opaque pages.
        if (transitionVisible) {
            requireNotNull(transition)
            val progress = turnState.transitionProgress.coerceIn(0f, 1f)
            val physicalSign = readerTurnPhysicalSign(rtl, transition.direction)
            val slideDistancePx = viewportWidthPx * transition.distanceFraction
            val targetOffsetX = if (zoomPanEnabled) {
                zoomTurnLandingOffsetX(transition.direction)
            } else {
                zoomPan.offsetX
            }
            if (transition.distanceFraction < 1f && !zoomPanEnabled) {
                // Spread shift: the two whole-spread layers cannot slide seamlessly
                // because each hugs the pages to its own spine — at the layer seam the
                // outer margins meet and open a gap at the spine. Instead draw one
                // paper background and the three page images (enter / stay / exit)
                // glued edge-to-edge, all travelling by the staying page's rendered
                // width; the leaving page fades out.
                fun halfPageWidthPx(pageIndex: Int): Float {
                    val dims = pageDimensions[pageIndex] ?: return viewportWidthPx / 2f
                    val w = dims.width?.toFloat() ?: return viewportWidthPx / 2f
                    val h = dims.height?.toFloat() ?: return viewportWidthPx / 2f
                    if (w <= 0f || h <= 0f) return viewportWidthPx / 2f
                    return minOf(viewportWidthPx / 2f, viewportHeightPx * (w / h))
                }

                val (enterPage, stayPage, exitPage) = readerShiftStripPages(
                    outgoingPage = transition.outgoingPage,
                    targetPage = transition.targetPage,
                    direction = transition.direction
                )
                val geometry = readerShiftStripGeometry(
                    physicalSign = physicalSign,
                    halfViewportPx = viewportWidthPx / 2f,
                    stayWidthPx = halfPageWidthPx(stayPage),
                    enterWidthPx = halfPageWidthPx(enterPage),
                    exitWidthPx = halfPageWidthPx(exitPage)
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(readerPageBackground)
                ) {
                    listOf(
                        // The entering page starts glued to the staying page, which puts
                        // a sliver of it inside the resting view's outer margin; fade it
                        // in over the first quarter so it does not pop into existence.
                        Triple(enterPage, geometry.enterStartLeftPx, (progress * 4f).coerceAtMost(1f)),
                        Triple(stayPage, geometry.stayStartLeftPx, 1f),
                        Triple(exitPage, geometry.exitStartLeftPx, 1f - progress)
                    ).forEach { (stripPage, startLeftPx, pageAlpha) ->
                        if (stripPage in 0 until pages) {
                            val widthDp = with(density) { halfPageWidthPx(stripPage).toDp() }
                            key(stripPage) {
                                Box(
                                    Modifier
                                        .fillMaxHeight()
                                        .width(widthDp)
                                        .graphicsLayer {
                                            translationX = startLeftPx + geometry.travelPx * progress
                                            alpha = pageAlpha
                                        }
                                ) {
                                    ReaderPageView(
                                        inputs = inputs,
                                        cursor = stripPage,
                                        portrait = true,
                                        pageBackground = readerPageBackground,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                ReaderPageView(
                    inputs = inputs,
                    cursor = transition.targetPage,
                    portrait = portrait,
                    pageBackground = readerPageBackground,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = -physicalSign * slideDistancePx * (1f - progress) + targetOffsetX
                            translationY = zoomPan.offsetY
                            scaleX = totalZoomScale
                            scaleY = totalZoomScale
                        }
                )
                ReaderPageView(
                    inputs = inputs,
                    cursor = transition.outgoingPage,
                    portrait = portrait,
                    pageBackground = readerPageBackground,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = physicalSign * slideDistancePx * progress + zoomPan.offsetX
                            translationY = zoomPan.offsetY
                            scaleX = totalZoomScale
                            scaleY = totalZoomScale
                        }
                )
            }
        }
    }
}
