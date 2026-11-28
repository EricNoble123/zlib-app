package com.qgming.zlib.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qgming.zlib.core.common.AppResult
import com.qgming.zlib.core.data.download.LocalFilesRepository
import com.qgming.zlib.core.data.reader.ReadingProgressStore
import com.qgming.zlib.core.data.settings.SettingsStore
import com.qgming.zlib.core.designsystem.userMessage
import com.qgming.zlib.core.model.EbookFiles
import com.qgming.zlib.core.model.LocalFile
import com.qgming.zlib.core.model.ReaderPreferences
import com.qgming.zlib.core.model.ReaderTheme
import com.qgming.zlib.core.model.ReadingProgress
import com.qgming.zlib.core.reader.PageDocument
import com.qgming.zlib.core.reader.ReaderChapter
import com.qgming.zlib.core.reader.ReaderDocument
import com.qgming.zlib.core.reader.ReaderDocumentFactory
import com.qgming.zlib.core.reader.TextDocument
import com.qgming.zlib.core.reader.TextBlock
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ReaderState {
    data object Loading : ReaderState

    data class Failed(val message: String) : ReaderState

    data class Text(
        val title: String,
        val chapters: List<ReaderChapter>,
        val chapter: Int,
        val blocks: List<TextBlock>,
        val truncated: Boolean = false,
        val loading: Boolean = false,
        /** Paragraph the view starts at when the chapter opens. */
        val initialBlock: Int = 0,
    ) : ReaderState

    data class Pages(
        val title: String,
        val pageCount: Int,
        val page: Int,
    ) : ReaderState
}

@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val files: LocalFilesRepository,
    private val documents: ReaderDocumentFactory,
    private val progress: ReadingProgressStore,
    private val settings: SettingsStore,
) : ViewModel() {

    private val _state = MutableStateFlow<ReaderState>(ReaderState.Loading)
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    val preferences: StateFlow<ReaderPreferences> = progress.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReaderPreferences())

    private var document: ReaderDocument? = null
    private var openedUri: String? = null
    private var opening: Job? = null

    fun open(uri: String, name: String) {
        if (openedUri == uri && document != null) return
        opening?.cancel()
        document?.let { runCatching { it.close() } }
        document = null
        openedUri = uri
        _state.value = ReaderState.Loading
        opening = viewModelScope.launch { load(uri, name) }
    }

    private suspend fun load(uri: String, name: String) {
        val extension = EbookFiles.extension(name).orEmpty()
        val tree = settings.read().downloadTreeUri
        val local = LocalFile(
            treeUri = tree.orEmpty(),
            uri = uri,
            name = name,
            extension = extension,
        )
        val validated = when (val result = files.readable(local)) {
            is AppResult.Failure -> {
                _state.value = ReaderState.Failed(result.error.userMessage())
                return
            }
            is AppResult.Success -> result.value
        }
        when (val opened = documents.open(validated)) {
            is AppResult.Failure -> _state.value = ReaderState.Failed(opened.error.userMessage())
            is AppResult.Success -> {
                val reader = opened.value
                document = reader
                when (reader) {
                    is TextDocument -> showText(reader, uri, first = true)
                    is PageDocument -> {
                        val saved = progress.read(uri)
                        _state.value = ReaderState.Pages(
                            title = reader.title,
                            pageCount = reader.pageCount,
                            page = saved.chapter.coerceIn(0, (reader.pageCount - 1).coerceAtLeast(0)),
                        )
                    }
                    else -> _state.value = ReaderState.Failed("")
                }
            }
        }
    }

    private suspend fun showText(
        reader: TextDocument,
        uri: String,
        first: Boolean,
        target: Int? = null,
        atEnd: Boolean = false,
        targetAnchor: String? = null,
    ) {
        val current = _state.value
        val saved = if (first) progress.read(uri) else null
        val chapter = (target ?: saved?.chapter ?: 0).coerceIn(0, (reader.chapters.size - 1).coerceAtLeast(0))
        // AT_END asks the view to land on the last page once the chapter is paginated.
        val block = when {
            atEnd -> AT_END
            target == null -> saved?.block ?: 0
            else -> 0
        }
        _state.value = ReaderState.Text(
            title = reader.title,
            chapters = reader.chapters,
            chapter = chapter,
            blocks = (current as? ReaderState.Text)?.blocks.orEmpty(),
            loading = true,
            initialBlock = block,
        )
        val text = reader.chapterText(chapter)
        // A toc entry may name a sub-section of the chapter: land on the block that carries the
        // anchor so tapping "So Be It" in the contents actually goes there.
        val start = if (target != null && block == 0) blockOf(text.blocks, targetAnchor) else block
        _state.value = ReaderState.Text(
            title = reader.title,
            chapters = reader.chapters,
            chapter = chapter,
            blocks = text.blocks,
            truncated = text.truncated,
            loading = false,
            initialBlock = start,
        )
        // The view reports the real anchor of the first visible page right after layout.
        progress.save(uri, ReadingProgress(chapter = chapter, block = if (start == AT_END) 0 else start))
    }

    /** Index of the block carrying [anchor], or the chapter start when the anchor is not there. */
    private fun blockOf(blocks: List<TextBlock>, anchor: String?): Int {
        if (anchor == null) return 0
        val index = blocks.indexOfFirst { it.anchor == anchor }
        return if (index >= 0) index else 0
    }

    fun goToChapter(index: Int, anchor: String? = null) {
        val reader = document as? TextDocument ?: return
        val uri = openedUri ?: return
        viewModelScope.launch { showText(reader, uri, first = false, target = index, targetAnchor = anchor) }
    }

    fun nextChapter() {
        val current = _state.value as? ReaderState.Text ?: return
        goToChapter((current.chapter + 1).coerceAtMost((current.chapters.size - 1).coerceAtLeast(0)))
    }

    fun previousChapter() {
        val current = _state.value as? ReaderState.Text ?: return
        val reader = document as? TextDocument ?: return
        val uri = openedUri ?: return
        if (current.chapter <= 0) return
        // Going back should land on the end of the previous chapter, like a paper book.
        viewModelScope.launch {
            showText(reader, uri, first = false, target = current.chapter - 1, atEnd = true)
        }
    }

    fun saveBlock(block: Int) {
        val current = _state.value as? ReaderState.Text ?: return
        val uri = openedUri ?: return
        if (current.loading) return
        viewModelScope.launch {
            progress.save(uri, ReadingProgress(chapter = current.chapter, block = block))
        }
    }

    fun onPageShown(page: Int) {
        val uri = openedUri ?: return
        viewModelScope.launch { progress.save(uri, ReadingProgress(chapter = page)) }
    }

    /** Renders one PDF page for the UI; the bitmap is owned by the caller. */
    suspend fun renderPage(index: Int, widthPx: Int): android.graphics.Bitmap? =
        (document as? PageDocument)?.renderPage(index, widthPx)

    fun setFontSize(sizeSp: Int) {
        viewModelScope.launch { progress.setFontSize(sizeSp) }
    }

    fun setLineHeight(scale: Float) {
        viewModelScope.launch { progress.setLineHeight(scale) }
    }

    fun setTheme(theme: ReaderTheme) {
        viewModelScope.launch { progress.setTheme(theme) }
    }

    fun setParagraphSpacing(dp: Int) {
        viewModelScope.launch { progress.setParagraphSpacing(dp) }
    }

    fun setMargin(dp: Int) {
        viewModelScope.launch { progress.setMargin(dp) }
    }

    fun setFirstLineIndent(enabled: Boolean) {
        viewModelScope.launch { progress.setFirstLineIndent(enabled) }
    }

    fun setShowFooter(enabled: Boolean) {
        viewModelScope.launch { progress.setShowFooter(enabled) }
    }

    internal companion object {
        /** Sentinel for [ReaderState.Text.initialBlock]: restore at the last page of the chapter. */
        const val AT_END = Int.MAX_VALUE
    }

    override fun onCleared() {
        opening?.cancel()
        document?.let { runCatching { it.close() } }
        document = null
        super.onCleared()
    }
}
