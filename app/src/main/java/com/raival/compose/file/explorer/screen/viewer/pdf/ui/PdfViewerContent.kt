package com.raival.compose.file.explorer.screen.viewer.pdf.ui

import android.util.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.isNot
import com.raival.compose.file.explorer.screen.viewer.pdf.PdfViewerInstance
import com.raival.compose.file.explorer.screen.viewer.pdf.misc.PdfPageHolder
import net.engawapg.lib.zoomable.ExperimentalZoomableApi
import net.engawapg.lib.zoomable.rememberZoomState
import net.engawapg.lib.zoomable.zoomableWithScroll

@OptIn(ExperimentalZoomableApi::class)
@Composable
fun PdfViewerContent(instance: PdfViewerInstance, onBackPress: () -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        val constraints = this.constraints
        var showToolbars by remember { mutableStateOf(true) }
        var isLoading by remember { mutableStateOf(true) }
        var errorMessage by remember { mutableStateOf<String?>(null) }
        val pdfPages = remember { mutableStateListOf<PdfPageHolder>() }
        var showInfoDialog by remember { mutableStateOf(false) }

        val listState = rememberLazyListState()
        val zoomState = rememberZoomState()
        var defaultPageSize by remember { mutableStateOf(Size(0, 0)) }
        val isFirstItemVisible by remember {
            derivedStateOf {
                listState.firstVisibleItemIndex == 0
            }
        }

        val visiblePageNumbers by remember {
            derivedStateOf {
                val visiblePages = listState.layoutInfo.visibleItemsInfo.map { visibleItem ->
                    visibleItem.index
                }.filter { it > 0 }
                buildString {
                    append(visiblePages.firstOrNull() ?: 1)
                    if (visiblePages.size > 1) {
                        append("-")
                        append(visiblePages.lastOrNull() ?: 1)
                    }
                }
            }
        }

        LaunchedEffect(isFirstItemVisible) {
            showToolbars = isFirstItemVisible
        }

        val density = LocalDensity.current
        LaunchedEffect(Unit) {
            // prepare() does its provider/renderer work on IO and calls back
            // on the main thread; previously the callback mutated snapshot
            // state (pdfPages/isLoading) from the IO thread.
            instance.prepare { success ->
                if (success && instance.defaultPageSize.width > 0) {
                    // Displayed page width: viewport minus the list's
                    // horizontal padding. Bitmaps are rendered for this
                    // width instead of a fixed multiple of the point size.
                    val horizontalPaddingPx = with(density) { 32.dp.roundToPx() }
                    val pageWidthPx = (constraints.maxWidth - horizontalPaddingPx)
                        .coerceAtLeast(1)
                    defaultPageSize = Size(
                        pageWidthPx,
                        instance.defaultPageSize.height * pageWidthPx /
                            instance.defaultPageSize.width
                    )
                    pdfPages.clear()
                    pdfPages.addAll(instance.pages)
                    isLoading = false
                } else {
                    errorMessage = globalClass.getString(R.string.failed_to_load_pdf)
                    isLoading = false
                }
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                instance.onClose()
            }
        }

        if (showInfoDialog) {
            InfoDialog(
                title = globalClass.getString(R.string.pdf_info),
                properties = instance.getInfo(),
                onDismiss = { showInfoDialog = false }
            )
        }

        when {
            isLoading -> LoadingScreen()
            errorMessage isNot null -> ErrorScreen(
                message = errorMessage!!,
                onClose = onBackPress
            )

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .zoomableWithScroll(
                            zoomState = zoomState,
                            onTap = { if (!isFirstItemVisible) showToolbars = !showToolbars }
                        ),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    item { Spacer(modifier = Modifier.height(100.dp)) }

                    items(
                        items = pdfPages,
                        key = { it.index }
                    ) { page ->
                        PdfPageItem(
                            page = page,
                            pageSize = defaultPageSize,
                            instance = instance,
                            zoomState = zoomState
                        )
                    }
                }
                PdfScrollbar(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(top = 110.dp, start = 4.dp),
                    listState = listState,
                    pageNumber = visiblePageNumbers,
                    totalPages = pdfPages.size
                )

                TopToolbar(
                    visible = showToolbars,
                    title = instance.metadata.name,
                    onBackClick = onBackPress,
                    onInfoClick = {
                        showInfoDialog = true
                    }
                )
            }
        }
    }
}

/**
 * Small in-house replacement for the nanihadesuka LazyColumnScrollbar
 * (JitPack dependency being removed). Non-draggable: it mirrors the old
 * look (6dp thumb at the start edge, page indicator while scrolling) from
 * the list's layout info. Item 0 is the toolbar spacer, so page items start
 * at index 1.
 */
@Composable
private fun PdfScrollbar(
    modifier: Modifier = Modifier,
    listState: LazyListState,
    pageNumber: String,
    totalPages: Int
) {
    if (totalPages <= 1) return

    val thumbFraction by remember(listState, totalPages) {
        derivedStateOf {
            val visible = listState.layoutInfo.visibleItemsInfo
                .count { it.index > 0 }
            (visible.toFloat() / totalPages).coerceIn(0.05f, 1f)
        }
    }
    val offsetFraction by remember(listState, totalPages) {
        derivedStateOf {
            val firstPageIndex = (listState.firstVisibleItemIndex - 1)
                .coerceAtLeast(0)
            (firstPageIndex.toFloat() / totalPages).coerceIn(0f, 1f)
        }
    }
    val isScrolling = listState.isScrollInProgress

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .width(48.dp)
    ) {
        val trackHeight = maxHeight
        val thumbHeight = trackHeight * thumbFraction
        val thumbOffset = (trackHeight - thumbHeight) * offsetFraction

        Box(
            modifier = Modifier
                .offset(y = thumbOffset)
                .width(6.dp)
                .height(thumbHeight)
                .clip(RoundedCornerShape(3.dp))
                .background(
                    if (isScrolling) colorScheme.primary
                    else colorScheme.surfaceContainerHigh
                )
        )
        if (isScrolling) {
            Box(
                modifier = Modifier
                    .offset(x = 10.dp, y = thumbOffset)
            ) {
                PageIndicator(
                    pageNumber = pageNumber,
                    isPressed = true,
                    totalPages = totalPages
                )
            }
        }
    }
}
