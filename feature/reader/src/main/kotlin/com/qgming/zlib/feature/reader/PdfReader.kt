package com.qgming.zlib.feature.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qgming.zlib.core.common.R as TextR
import com.qgming.zlib.core.designsystem.ZlibLoadingIndicator
import kotlinx.coroutines.flow.distinctUntilChanged
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.ChevronBackward

/** Fixed-layout reading: one rendered page per list item, drawn only while visible. */
@Composable
internal fun PdfReader(
    state: ReaderState.Pages,
    palette: ReaderPalette,
    onBack: () -> Unit,
    viewModel: ReaderViewModel,
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = state.page.coerceIn(0, (state.pageCount - 1).coerceAtLeast(0)),
    )
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { viewModel.onPageShown(it) }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 92.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.pageCount) { index ->
                PdfPageImage(index = index, render = viewModel::renderPage, palette = palette)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.background)
                .statusBarsPadding()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, content = {
                Icon(MiuixIcons.Glass.ChevronBackward, contentDescription = null, tint = palette.text)
            })
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = state.title,
                    color = palette.text,
                    style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(TextR.string.text_reader_page_progress, listState.firstVisibleItemIndex + 1, state.pageCount),
                    color = palette.muted,
                    style = TextStyle(fontSize = 12.sp),
                )
            }
        }
    }
}

@Composable
private fun PdfPageImage(
    index: Int,
    render: suspend (Int, Int) -> Bitmap?,
    palette: ReaderPalette,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        var bitmap by remember(index, widthPx) { mutableStateOf<Bitmap?>(null) }
        val renderPage = rememberUpdatedRender(render)
        LaunchedEffect(index, widthPx) {
            if (bitmap == null) bitmap = renderPage(index, widthPx)
        }
        val image = bitmap
        if (image == null) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(0.72f).background(palette.surface),
                contentAlignment = Alignment.Center,
            ) { ZlibLoadingIndicator() }
        } else {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun rememberUpdatedRender(render: suspend (Int, Int) -> Bitmap?): suspend (Int, Int) -> Bitmap? {
    val latest = androidx.compose.runtime.rememberUpdatedState(render)
    return { page, width -> latest.value(page, width) }
}
