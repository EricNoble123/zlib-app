package com.qgming.zlib.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qgming.zlib.core.common.appText
import com.qgming.zlib.core.common.R as TextR
import com.qgming.zlib.core.designsystem.ZlibGlassBottomSheet
import com.qgming.zlib.core.designsystem.ZlibLoading
import com.qgming.zlib.core.designsystem.ZlibStateCard
import com.qgming.zlib.core.model.ReaderPreferences
import com.qgming.zlib.core.model.ReaderTheme
import com.qgming.zlib.core.reader.ReaderChapter
import com.qgming.zlib.core.reader.TextBlock
import com.qgming.zlib.core.reader.TextKind
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import androidx.compose.ui.res.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.ChevronBackward
import top.yukonga.miuix.kmp.icon.glass.NotesOutline
import top.yukonga.miuix.kmp.icon.glass.Tune

/** Colours for one reading surface; independent of the app theme on purpose. */
internal data class ReaderPalette(val background: Color, val text: Color, val muted: Color, val surface: Color)

@Composable
internal fun readerPalette(theme: ReaderTheme): ReaderPalette = when (theme) {
    ReaderTheme.SYSTEM -> {
        val dark = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.background.luminance() < 0.5f
        if (dark) ReaderPalette(Color(0xFF101012), Color(0xFFC8C8CD), Color(0xFF7A7A80), Color(0xFF1C1C1E))
        else ReaderPalette(Color(0xFFF7F7F7), Color(0xFF1B1B1D), Color(0xFF6C6C72), Color(0xFFEDEDED))
    }
    ReaderTheme.PAPER -> ReaderPalette(Color(0xFFF6EFDF), Color(0xFF2C2823), Color(0xFF7A7266), Color(0xFFEDE4D0))
    ReaderTheme.NIGHT -> ReaderPalette(Color(0xFF1B1B1E), Color(0xFFC6C6CA), Color(0xFF76767C), Color(0xFF26262A))
    ReaderTheme.BLACK -> ReaderPalette(Color(0xFF000000), Color(0xFFB4B4B8), Color(0xFF6A6A70), Color(0xFF141416))
}

/** Where the reader is opened from: a local file the library already validated. */
@Composable
fun ReaderScreen(
    uri: String,
    name: String,
    onBack: () -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
) {
    LaunchedEffect(uri) { viewModel.open(uri, name) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val palette = readerPalette(preferences.theme)

    Box(Modifier.fillMaxSize().background(palette.background)) {
        when (val current = state) {
            ReaderState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ZlibLoading() }
            is ReaderState.Failed -> Column(
                Modifier.fillMaxSize().statusBarsPadding().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ZlibStateCard(
                    title = stringResource(TextR.string.text_reader_open_failed),
                    message = current.message,
                    onAction = { viewModel.open(uri, name) },
                )
                Spacer(Modifier.height(16.dp))
                ReaderAction(stringResource(TextR.string.text_back), palette = palette, onClick = onBack)
            }
            is ReaderState.Text -> TextReader(current, preferences, palette, onBack, viewModel)
            is ReaderState.Pages -> PdfReader(current, palette, onBack, viewModel)
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun TextReader(
    state: ReaderState.Text,
    preferences: ReaderPreferences,
    palette: ReaderPalette,
    onBack: () -> Unit,
    viewModel: ReaderViewModel,
) {
    var sheet by rememberSaveable { mutableStateOf("") }
    Box(Modifier.fillMaxSize()) {
        key(state.chapter) {
            ChapterBody(state, preferences, palette, onScroll = viewModel::saveBlock)
        }
        ReaderTopBar(
            title = state.title,
            subtitle = chapterTitle(state),
            palette = palette,
            onBack = onBack,
            onOpenToc = { sheet = "toc" },
            onOpenSettings = { sheet = "settings" },
        )
        ReaderBottomBar(
            palette = palette,
            chapter = state.chapter,
            total = state.chapters.size,
            hasPrevious = state.chapter > 0,
            hasNext = state.chapter < state.chapters.lastIndex,
            onPrevious = viewModel::previousChapter,
            onNext = viewModel::nextChapter,
        )
    }

    ZlibGlassBottomSheet(
        show = sheet == "toc",
        title = stringResource(TextR.string.text_reader_toc),
        onDismiss = { sheet = "" },
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(state.chapters, key = { it.index }) { chapter ->
                val selected = chapter.index == state.chapter
                Text(
                    text = chapter.title.ifBlank {
                        stringResource(TextR.string.text_reader_chapter_n, chapter.index + 1)
                    },
                    color = if (selected) palette.text else palette.muted,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .background(
                            if (selected) palette.surface else Color.Transparent,
                            RoundedCornerShape(10.dp),
                        )
                        .clickable {
                            sheet = ""
                            if (!selected) viewModel.goToChapter(chapter.index)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    style = TextStyle(fontSize = 15.sp),
                )
            }
        }
    }

    ZlibGlassBottomSheet(
        show = sheet == "settings",
        title = stringResource(TextR.string.text_reader_settings),
        onDismiss = { sheet = "" },
    ) {
        ReaderSettings(preferences, palette, viewModel)
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun ChapterBody(
    state: ReaderState.Text,
    preferences: ReaderPreferences,
    palette: ReaderPalette,
    onScroll: (Int) -> Unit,
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = state.initialBlock.coerceIn(0, (state.blocks.size - 1).coerceAtLeast(0)),
    )
    LaunchedEffect(listState, state.loading) {
        if (state.loading) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .debounce(800)
            .collect(onScroll)
    }
    val textStyle = TextStyle(
        fontSize = preferences.safeFontSizeSp.sp,
        lineHeight = (preferences.safeFontSizeSp * preferences.safeLineHeight).sp,
        color = palette.text,
        textIndent = TextIndent(firstLine = 2.em),
    )
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 96.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.loading && state.blocks.isEmpty()) {
            item("loading") { ZlibLoading() }
        } else if (state.blocks.isEmpty()) {
            item("empty") {
                Text(
                    text = stringResource(TextR.string.text_reader_empty_chapter),
                    color = palette.muted,
                    style = TextStyle(fontSize = 15.sp),
                )
            }
        }
        itemsIndexed(state.blocks) { index, block ->
            BlockText(
                block = block,
                style = textStyle,
                palette = palette,
                first = index == 0,
            )
        }
        if (state.truncated) {
            item("truncated") {
                Text(
                    text = stringResource(TextR.string.text_reader_chapter_truncated),
                    color = palette.muted,
                    modifier = Modifier.padding(top = 12.dp),
                    style = TextStyle(fontSize = 13.sp),
                )
            }
        }
    }
}

@Composable
private fun BlockText(block: TextBlock, style: TextStyle, palette: ReaderPalette, first: Boolean) {
    when (block.kind) {
        TextKind.SEPARATOR -> Box(
            Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(palette.surface),
        )
        TextKind.HEADING -> Text(
            text = block.text,
            color = palette.text,
            style = style.copy(
                textIndent = TextIndent.None,
                fontSize = (style.fontSize.value * 1.12f).sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = (style.lineHeight.value * 1.05f).sp,
            ),
        )
        TextKind.QUOTE -> Row(Modifier.fillMaxWidth()) {
            Box(Modifier.width(3.dp).heightIn(min = 20.dp).background(palette.muted))
            Text(
                text = block.text,
                modifier = Modifier.padding(start = 12.dp),
                color = palette.muted,
                style = style.copy(textIndent = TextIndent.None),
            )
        }
        TextKind.BULLET -> Text(
            text = "· ${block.text}",
            color = palette.text,
            style = style.copy(textIndent = TextIndent.None),
        )
        TextKind.PARAGRAPH, TextKind.TITLE -> Text(
            text = block.text,
            color = palette.text,
            style = if (first) style.copy(textIndent = TextIndent.None) else style,
        )
    }
}

@Composable
private fun ReaderTopBar(
    title: String,
    subtitle: String,
    palette: ReaderPalette,
    onBack: () -> Unit,
    onOpenToc: () -> Unit,
    onOpenSettings: () -> Unit,
) {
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
                text = title,
                color = palette.text,
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = palette.muted,
                    style = TextStyle(fontSize = 12.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onOpenToc, content = {
            Icon(MiuixIcons.Glass.Normal.NotesOutline, contentDescription = null, tint = palette.text)
        })
        IconButton(onClick = onOpenSettings, content = {
            Icon(MiuixIcons.Glass.Tune, contentDescription = null, tint = palette.text)
        })
    }
}

@Composable
private fun ReaderBottomBar(
    palette: ReaderPalette,
    chapter: Int,
    total: Int,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(bottom = 18.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(palette.surface.copy(alpha = 0.92f))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ReaderAction(
                text = stringResource(TextR.string.text_reader_previous_chapter),
                enabled = hasPrevious,
                palette = palette,
                onClick = onPrevious,
            )
            Text(
                text = "${(chapter + 1).coerceAtMost(total.coerceAtLeast(1))} / ${total.coerceAtLeast(1)}",
                color = palette.muted,
                style = TextStyle(fontSize = 13.sp),
            )
            ReaderAction(
                text = stringResource(TextR.string.text_reader_next_chapter),
                enabled = hasNext,
                palette = palette,
                onClick = onNext,
            )
        }
    }
}

@Composable
private fun ReaderSettings(
    preferences: ReaderPreferences,
    palette: ReaderPalette,
    viewModel: ReaderViewModel,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        SettingStepper(
            label = stringResource(TextR.string.text_reader_font_size),
            value = preferences.safeFontSizeSp.toString(),
            canDecrease = preferences.safeFontSizeSp > ReaderPreferences.MIN_FONT_SIZE,
            canIncrease = preferences.safeFontSizeSp < ReaderPreferences.MAX_FONT_SIZE,
            onDecrease = { viewModel.setFontSize(preferences.safeFontSizeSp - 1) },
            onIncrease = { viewModel.setFontSize(preferences.safeFontSizeSp + 1) },
            palette = palette,
        )
        SettingStepper(
            label = stringResource(TextR.string.text_reader_line_height),
            value = String.format(java.util.Locale.US, "%.1f", preferences.safeLineHeight),
            canDecrease = preferences.safeLineHeight > ReaderPreferences.MIN_LINE_HEIGHT,
            canIncrease = preferences.safeLineHeight < ReaderPreferences.MAX_LINE_HEIGHT,
            onDecrease = { viewModel.setLineHeight(preferences.safeLineHeight - 0.1f) },
            onIncrease = { viewModel.setLineHeight(preferences.safeLineHeight + 0.1f) },
            palette = palette,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(TextR.string.text_reader_background),
                color = palette.text,
                style = TextStyle(fontSize = 15.sp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ReaderTheme.entries.forEach { theme ->
                    val selected = theme == preferences.theme
                    Text(
                        text = stringResource(readerThemeLabel(theme)),
                        color = if (selected) palette.text else palette.muted,
                        modifier = Modifier
                            .weight(1f)
                            .background(
                                if (selected) palette.text.copy(alpha = 0.12f) else Color.Transparent,
                                RoundedCornerShape(10.dp),
                            )
                            .clickable { viewModel.setTheme(theme) }
                            .padding(vertical = 10.dp),
                        style = TextStyle(fontSize = 14.sp, textAlign = TextAlign.Center),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingStepper(
    label: String,
    value: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    palette: ReaderPalette,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, style = TextStyle(fontSize = 15.sp), modifier = Modifier.weight(1f))
        ReaderAction(text = "－", enabled = canDecrease, palette = palette, onClick = onDecrease)
        Text(
            text = value,
            modifier = Modifier.width(52.dp),
            style = TextStyle(fontSize = 15.sp, textAlign = TextAlign.Center),
        )
        ReaderAction(text = "＋", enabled = canIncrease, palette = palette, onClick = onIncrease)
    }
}

/** Width-fitted action used inside rows; the shared menu action is full width by design. */
@Composable
private fun ReaderAction(
    text: String,
    palette: ReaderPalette,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        color = if (enabled) palette.text else palette.muted.copy(alpha = 0.45f),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        style = TextStyle(fontSize = 15.sp),
    )
}

private fun readerThemeLabel(theme: ReaderTheme): Int = when (theme) {
    ReaderTheme.SYSTEM -> TextR.string.text_reader_theme_system
    ReaderTheme.PAPER -> TextR.string.text_reader_theme_paper
    ReaderTheme.NIGHT -> TextR.string.text_reader_theme_night
    ReaderTheme.BLACK -> TextR.string.text_reader_theme_black
}

internal fun chapterTitle(state: ReaderState.Text): String {
    val chapter: ReaderChapter? = state.chapters.getOrNull(state.chapter)
    return chapter?.title?.takeIf { it.isNotBlank() }
        ?: appText(TextR.string.text_reader_chapter_n, state.chapter + 1)
}
