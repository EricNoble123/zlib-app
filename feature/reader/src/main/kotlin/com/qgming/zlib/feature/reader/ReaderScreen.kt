package com.qgming.zlib.feature.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qgming.zlib.core.common.appText
import com.qgming.zlib.core.designsystem.ZlibGlassBottomSheet
import com.qgming.zlib.core.designsystem.ZlibLoading
import com.qgming.zlib.core.designsystem.ZlibStateCard
import com.qgming.zlib.core.model.ReaderPreferences
import com.qgming.zlib.core.model.ReaderTheme
import com.qgming.zlib.core.reader.ReaderChapter
import com.qgming.zlib.core.reader.TextBlock
import com.qgming.zlib.core.reader.TextKind
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import com.qgming.zlib.core.common.R as TextR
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

@Composable
private fun TextReader(
    state: ReaderState.Text,
    preferences: ReaderPreferences,
    palette: ReaderPalette,
    onBack: () -> Unit,
    viewModel: ReaderViewModel,
) {
    var sheet by rememberSaveable { mutableStateOf("") }
    // The chrome hides while reading, like a paper page; a tap in the middle brings it back.
    var chrome by rememberSaveable { mutableStateOf(true) }

    Box(Modifier.fillMaxSize()) {
        // initialBlock is part of the key: opening a chapter in two steps (loading state first,
        // text second) must not leave the view anchored where the chapter starts. Without it the
        // state that happened to render first won the race, so tapping a nested toc entry landed on
        // the chapter's first page as often as on the section it named.
        key(state.chapter, state.initialBlock) {
            PagedChapter(
                state = state,
                preferences = preferences,
                palette = palette,
                onPreviousChapter = viewModel::previousChapter,
                onNextChapter = viewModel::nextChapter,
                onAnchor = viewModel::saveBlock,
                onToggleChrome = { chrome = !chrome },
            )
        }
        if (chrome) {
            ReaderTopBar(
                title = state.title,
                subtitle = chapterTitle(state),
                palette = palette,
                onBack = onBack,
                onOpenToc = { sheet = "toc" },
                onOpenSettings = { sheet = "settings" },
            )
            ReaderChapterBar(
                palette = palette,
                chapter = state.chapter,
                total = state.chapters.size,
                hasPrevious = state.chapter > 0,
                hasNext = state.chapter < state.chapters.lastIndex,
                onPrevious = viewModel::previousChapter,
                onNext = viewModel::nextChapter,
            )
        }
    }

    ZlibGlassBottomSheet(
        show = sheet == "toc",
        title = stringResource(TextR.string.text_reader_toc),
        onDismiss = { sheet = "" },
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(state.chapters, key = { it.index }) { chapter ->
                val selected = chapter.index == state.chapter
                Column(Modifier.fillMaxWidth()) {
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
                    // Nested entries belong to the chapter above them; indented so the toc reads
                    // as the tree the book ships, instead of a flat run of look-alike rows.
                    chapter.sections.forEach { section ->
                        Text(
                            text = section.title,
                            color = palette.muted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 26.dp, end = 12.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    sheet = ""
                                    viewModel.goToChapter(chapter.index, section.anchor)
                                }
                                .padding(vertical = 8.dp),
                            style = TextStyle(fontSize = 13.sp),
                        )
                    }
                }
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

/**
 * One chapter, laid out as discrete pages.
 *
 * Pages are computed from the real text layout (see [ChapterPaginator]), so a chapter flows across
 * screens the way a printed book does. Dragging or tapping the left/right third turns a page; at the
 * chapter boundary the turn continues into the neighbouring chapter instead of stopping.
 */
@Composable
private fun PagedChapter(
    state: ReaderState.Text,
    preferences: ReaderPreferences,
    palette: ReaderPalette,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onAnchor: (Int) -> Unit,
    onToggleChrome: () -> Unit,
) {
    if (state.blocks.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.loading) {
                ZlibLoading()
            } else {
                Text(
                    text = stringResource(TextR.string.text_reader_empty_chapter),
                    color = palette.muted,
                    style = TextStyle(fontSize = 15.sp),
                )
            }
        }
        return
    }

    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val margin = preferences.safeMarginDp.dp
    val gap = preferences.safeParagraphSpacingDp.dp
    val separatorHeight = 13.dp
    val footerHeight = if (preferences.showFooter) 26.dp else 0.dp
    // Kept in sync with ReaderTopBar and ReaderChapterBar; both float over the page area.
    val topBarHeight = 56.dp
    val chapterBarHeight = 62.dp

    val baseStyle = remember(preferences.safeFontSizeSp, preferences.safeLineHeight, preferences.firstLineIndent, palette) {
        TextStyle(
            fontSize = preferences.safeFontSizeSp.sp,
            lineHeight = (preferences.safeFontSizeSp * preferences.safeLineHeight).sp,
            color = palette.text,
            // Justified text is what a Chinese-language page expects; align on both edges.
            textAlign = TextAlign.Justify,
            textIndent = if (preferences.firstLineIndent) TextIndent(firstLine = 2.em) else null,
        )
    }
    val styleOf: (TextBlock) -> TextStyle = remember(baseStyle, palette) {
        { block ->
            when (block.kind) {
                TextKind.HEADING -> baseStyle.copy(
                    textIndent = null,
                    fontSize = (baseStyle.fontSize.value * 1.14f).sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Start,
                )
                TextKind.TITLE -> baseStyle.copy(
                    textIndent = null,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Start,
                )
                TextKind.QUOTE -> baseStyle.copy(textIndent = null, color = palette.muted)
                TextKind.BULLET -> baseStyle.copy(textIndent = null, textAlign = TextAlign.Start)
                TextKind.PARAGRAPH, TextKind.SEPARATOR -> baseStyle
            }
        }
    }
    val sourceBlocks = remember(state.blocks) {
        state.blocks.map { block ->
            if (block.kind == TextKind.BULLET) block.copy(text = "· ${block.text}") else block
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            // The chrome floats over the page, so the page has to keep clear of it: without the
            // top inset the first line of every page sat under the title bar, and the chapter
            // heading - the one block that proves the chapter was split - was hidden completely.
            .padding(top = topBarHeight)
            .navigationBarsPadding(),
    ) {
        val widthPx = constraints.maxWidth
        // Captured before entering RowScope, where BoxWithConstraintsScope is no longer in scope.
        val pageWidth = maxWidth
        // Rounded once, per side, exactly like the padding that will draw the page: measuring with
        // round(2 * margin) instead of 2 * round(margin) can differ by a pixel and shift a line.
        val marginPx = with(density) { margin.roundToPx() }
        val contentWidthPx = (widthPx - marginPx * 2).coerceAtLeast(1)
        // Reserved for the chapter bar drawn at the bottom: otherwise it covered the footer, and
        // the last line of a page could sit underneath it.
        val pageHeight = maxHeight - footerHeight - chapterBarHeight
        // Two dp of slack: rendering and measurement agree, but sub-pixel rounding must not push
        // the last line of a page over the edge.
        val contentHeightPx = with(density) { (pageHeight - 2.dp).toPx() }.roundToInt().coerceAtLeast(1)
        val gapPx = with(density) { gap.toPx() }
        val separatorPx = with(density) { separatorHeight.toPx() }

        val pages = remember(sourceBlocks, baseStyle, contentWidthPx, contentHeightPx, gapPx) {
            ChapterPaginator.paginate(
                blocks = sourceBlocks,
                measurer = measurer,
                widthPx = contentWidthPx,
                heightPx = contentHeightPx,
                paragraphGapPx = gapPx,
                separatorHeightPx = separatorPx,
                styleOf = styleOf,
            )
        }

        // Anchor survives re-pagination so a text-size change keeps the reader on the same words.
        var anchor by remember { mutableIntStateOf(state.initialBlock) }
        var page by remember(pages) { mutableIntStateOf(resolvePage(pages, anchor)) }
        val offsetX = remember { Animatable(0f) }
        var turning by remember { mutableStateOf(false) }
        // Set while a chapter turn is in flight: the old page has slid away but the new one is not
        // laid out yet, so the surface is painted instead of showing a half-empty page.
        var cover by remember { mutableStateOf(false) }
        LaunchedEffect(sourceBlocks) { cover = false }

        LaunchedEffect(page, pages) {
            pages.getOrNull(page)?.let {
                anchor = it.anchor
                onAnchor(it.anchor)
            }
        }

        suspend fun settle(forward: Boolean) {
            if (turning || pages.isEmpty()) return
            turning = true
            try {
                offsetX.animateTo(
                    targetValue = if (forward) -widthPx.toFloat() else widthPx.toFloat(),
                    animationSpec = tween(durationMillis = 160),
                )
                val canPage = if (forward) page < pages.lastIndex else page > 0
                if (canPage) {
                    page += if (forward) 1 else -1
                } else {
                    cover = true
                    if (forward) onNextChapter() else onPreviousChapter()
                }
            } finally {
                offsetX.snapTo(0f)
                turning = false
            }
        }

        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(pageHeight)
                    .clipToBounds()
                    .pointerInput(pages.size, page, turning) {
                        detectTapGestures { position ->
                            when {
                                position.x < size.width / 3f -> scope.launch { settle(forward = false) }
                                position.x > size.width * 2 / 3f -> scope.launch { settle(forward = true) }
                                else -> onToggleChrome()
                            }
                        }
                    }
                    .pointerInput(pages.size, widthPx) {
                        detectHorizontalDragGestures(
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                if (!turning) {
                                    scope.launch {
                                        offsetX.snapTo(
                                            (offsetX.value + dragAmount)
                                                .coerceIn(-widthPx.toFloat(), widthPx.toFloat()),
                                        )
                                    }
                                }
                            },
                            onDragEnd = {
                                val shift = offsetX.value
                                val threshold = widthPx * 0.2f
                                when {
                                    shift <= -threshold -> scope.launch { settle(forward = true) }
                                    shift >= threshold -> scope.launch { settle(forward = false) }
                                    else -> scope.launch {
                                        offsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                                    }
                                }
                            },
                            onDragCancel = { scope.launch { offsetX.animateTo(0f, spring()) } },
                        )
                    },
            ) {
                Row(
                    Modifier
                        // The strip is three screens wide; centring it puts the current page
                        // exactly over the viewport with one neighbour a screen away on each side,
                        // so the shift below is a pure drag offset and starts at zero.
                        .align(Alignment.Center)
                        .requiredWidth(pageWidth * 3f)
                        .height(pageHeight)
                        // A draw-time shift, not Modifier.offset: offset re-runs layout every
                        // frame while dragging, and the strip only ever needs to move on screen.
                        .graphicsLayer {
                            translationX = offsetX.value
                        },
                ) {
                    ChapterPage(pages.getOrNull(page - 1), pageWidth, pageHeight, margin, gap, separatorHeight, palette)
                    ChapterPage(pages.getOrNull(page), pageWidth, pageHeight, margin, gap, separatorHeight, palette)
                    ChapterPage(pages.getOrNull(page + 1), pageWidth, pageHeight, margin, gap, separatorHeight, palette)
                }
                // Painted over the page area (not added to the column below), otherwise the sheet
                // would cover only the footer strip and the page would still show through.
                if (cover) Box(Modifier.fillMaxSize().background(palette.background))
            }
            if (preferences.showFooter) {
                ReaderFooter(
                    chapterTitle = chapterTitle(state),
                    page = page,
                    pageCount = pages.size,
                    chapter = state.chapter,
                    chapterTotal = state.chapters.size,
                    palette = palette,
                    margin = margin,
                    height = footerHeight,
                )
            }
        }
    }
}

/** First page whose first paragraph is at or past [anchor]; AT_END lands on the last page. */
private fun resolvePage(pages: List<ReaderPage>, anchor: Int): Int {
    if (pages.isEmpty()) return 0
    if (anchor >= ReaderViewModel.AT_END) return pages.lastIndex
    if (anchor <= 0) return 0
    // The page that *contains* the target, not the first one that starts after it: a contents
    // entry pointing at a heading partway down a page would otherwise skip past that heading.
    val found = pages.indexOfLast { it.anchor <= anchor }
    return if (found < 0) 0 else found
}

@Composable
private fun ChapterPage(
    page: ReaderPage?,
    width: Dp,
    height: Dp,
    margin: Dp,
    gap: Dp,
    separatorHeight: Dp,
    palette: ReaderPalette,
) {
    // requiredWidth/requiredHeight for the same reason as the strip above: a page inside a Row is
    // measured with the space that is left, and a plain width() would shrink it to nothing.
    Column(
        Modifier.requiredWidth(width).requiredHeight(height)
            .clipToBounds().padding(horizontal = margin),
    ) {
        page?.blocks?.forEachIndexed { index, block ->
            if (index > 0) Spacer(Modifier.height(gap))
            when (block.kind) {
                TextKind.SEPARATOR -> Box(
                    Modifier.fillMaxWidth().height(separatorHeight),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(palette.surface))
                }
                // Body text goes through the same foundation layout that measured the page, so a
                // page break can never disagree with what is actually drawn.
                else -> BasicText(
                    text = block.text,
                    modifier = Modifier.fillMaxWidth(),
                    style = block.style,
                    softWrap = true,
                    maxLines = Int.MAX_VALUE,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}

@Composable
private fun ReaderFooter(
    chapterTitle: String,
    page: Int,
    pageCount: Int,
    chapter: Int,
    chapterTotal: Int,
    palette: ReaderPalette,
    margin: Dp,
    height: Dp,
) {
    val total = chapterTotal.coerceAtLeast(1)
    val fraction = (page + 1).toFloat() / pageCount.coerceAtLeast(1)
    val progress = ((chapter + fraction) / total).coerceIn(0f, 1f)
    Row(
        Modifier.fillMaxWidth().height(height).padding(horizontal = margin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = chapterTitle,
            color = palette.muted,
            style = TextStyle(fontSize = 11.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${page + 1} / ${pageCount.coerceAtLeast(1)}",
            color = palette.muted,
            style = TextStyle(fontSize = 11.sp),
        )
        Text(
            text = String.format(java.util.Locale.US, "%.1f%%", progress * 100f),
            color = palette.muted,
            style = TextStyle(fontSize = 11.sp),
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
            .background(palette.background.copy(alpha = 0.94f))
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
private fun ReaderChapterBar(
    palette: ReaderPalette,
    chapter: Int,
    total: Int,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(bottom = 18.dp),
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
        SettingStepper(
            label = stringResource(TextR.string.text_reader_paragraph_spacing),
            value = preferences.safeParagraphSpacingDp.toString(),
            canDecrease = preferences.safeParagraphSpacingDp > ReaderPreferences.MIN_PARAGRAPH_SPACING,
            canIncrease = preferences.safeParagraphSpacingDp < ReaderPreferences.MAX_PARAGRAPH_SPACING,
            onDecrease = { viewModel.setParagraphSpacing(preferences.safeParagraphSpacingDp - 2) },
            onIncrease = { viewModel.setParagraphSpacing(preferences.safeParagraphSpacingDp + 2) },
            palette = palette,
        )
        SettingStepper(
            label = stringResource(TextR.string.text_reader_margin),
            value = preferences.safeMarginDp.toString(),
            canDecrease = preferences.safeMarginDp > ReaderPreferences.MIN_MARGIN,
            canIncrease = preferences.safeMarginDp < ReaderPreferences.MAX_MARGIN,
            onDecrease = { viewModel.setMargin(preferences.safeMarginDp - 4) },
            onIncrease = { viewModel.setMargin(preferences.safeMarginDp + 4) },
            palette = palette,
        )
        SettingToggle(
            label = stringResource(TextR.string.text_reader_indent),
            checked = preferences.firstLineIndent,
            palette = palette,
            onToggle = viewModel::setFirstLineIndent,
        )
        SettingToggle(
            label = stringResource(TextR.string.text_reader_footer),
            checked = preferences.showFooter,
            palette = palette,
            onToggle = viewModel::setShowFooter,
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

@Composable
private fun SettingToggle(
    label: String,
    checked: Boolean,
    palette: ReaderPalette,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onToggle(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = TextStyle(fontSize = 15.sp), modifier = Modifier.weight(1f))
        Text(
            text = if (checked) "✓" else "－",
            color = if (checked) palette.text else palette.muted,
            modifier = Modifier
                .background(
                    if (checked) palette.text.copy(alpha = 0.12f) else Color.Transparent,
                    RoundedCornerShape(8.dp),
                )
                .padding(horizontal = 12.dp, vertical = 6.dp),
            style = TextStyle(fontSize = 14.sp),
        )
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
