package com.qgming.zlib.core.data.reader

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.qgming.zlib.core.common.AppDispatchers
import com.qgming.zlib.core.model.ReaderPreferences
import com.qgming.zlib.core.model.ReaderTheme
import com.qgming.zlib.core.model.ReadingProgress
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.readerDataStore: DataStore<Preferences> by preferencesDataStore(name = "zlib_reader")

/**
 * Reading position and appearance.
 *
 * Kept out of the Room schema on purpose: this is per-install UI state, not library data, so it can
 * be reset or extended without a migration. Keys are hashed so a SAF URI never becomes a file name.
 */
interface ReadingProgressStore {
    val preferences: Flow<ReaderPreferences>
    suspend fun readPreferences(): ReaderPreferences
    suspend fun setFontSize(sizeSp: Int)
    suspend fun setLineHeight(scale: Float)
    suspend fun setTheme(theme: ReaderTheme)
    suspend fun setParagraphSpacing(dp: Int)
    suspend fun setMargin(dp: Int)
    suspend fun setFirstLineIndent(enabled: Boolean)
    suspend fun setShowFooter(enabled: Boolean)
    suspend fun read(uri: String): ReadingProgress
    suspend fun save(uri: String, progress: ReadingProgress)
    suspend fun clear(uri: String)
}

@Singleton
class DataStoreReadingProgressStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: AppDispatchers,
) : ReadingProgressStore {

    private val dataStore = context.readerDataStore

    override val preferences: Flow<ReaderPreferences> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { values ->
            val defaults = ReaderPreferences()
            ReaderPreferences(
                fontSizeSp = values[FONT_SIZE] ?: defaults.fontSizeSp,
                lineHeight = values[LINE_HEIGHT] ?: defaults.lineHeight,
                theme = values[THEME]?.let { name -> ReaderTheme.entries.firstOrNull { it.name == name } }
                    ?: ReaderTheme.SYSTEM,
                paragraphSpacingDp = values[PARAGRAPH_SPACING] ?: defaults.paragraphSpacingDp,
                marginDp = values[MARGIN] ?: defaults.marginDp,
                firstLineIndent = values[FIRST_LINE_INDENT] ?: defaults.firstLineIndent,
                showFooter = values[SHOW_FOOTER] ?: defaults.showFooter,
            )
        }

    override suspend fun readPreferences(): ReaderPreferences = preferences.first()

    override suspend fun setFontSize(sizeSp: Int) = edit { values ->
        values[FONT_SIZE] = sizeSp.coerceIn(ReaderPreferences.MIN_FONT_SIZE, ReaderPreferences.MAX_FONT_SIZE)
    }

    override suspend fun setLineHeight(scale: Float) = edit { values ->
        values[LINE_HEIGHT] = scale.coerceIn(ReaderPreferences.MIN_LINE_HEIGHT, ReaderPreferences.MAX_LINE_HEIGHT)
    }

    override suspend fun setTheme(theme: ReaderTheme) = edit { values ->
        values[THEME] = theme.name
    }

    override suspend fun setParagraphSpacing(dp: Int) = edit { values ->
        values[PARAGRAPH_SPACING] = dp.coerceIn(
            ReaderPreferences.MIN_PARAGRAPH_SPACING,
            ReaderPreferences.MAX_PARAGRAPH_SPACING,
        )
    }

    override suspend fun setMargin(dp: Int) = edit { values ->
        values[MARGIN] = dp.coerceIn(ReaderPreferences.MIN_MARGIN, ReaderPreferences.MAX_MARGIN)
    }

    override suspend fun setFirstLineIndent(enabled: Boolean) = edit { values ->
        values[FIRST_LINE_INDENT] = enabled
    }

    override suspend fun setShowFooter(enabled: Boolean) = edit { values ->
        values[SHOW_FOOTER] = enabled
    }

    override suspend fun read(uri: String): ReadingProgress = withContext(dispatchers.io) {
        val saved = dataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .first()[progressKey(uri)]
            ?: return@withContext ReadingProgress()
        parse(saved)
    }

    override suspend fun save(uri: String, progress: ReadingProgress) = edit { values ->
        values[progressKey(uri)] = "${progress.chapter}|${progress.block}|${System.currentTimeMillis()}"
    }

    override suspend fun clear(uri: String) = edit { values ->
        values.remove(progressKey(uri))
    }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        withContext(dispatchers.io) {
            dataStore.edit { values -> block(values) }
        }
    }

    private fun parse(value: String): ReadingProgress {
        val parts = value.split('|')
        val chapter = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val block = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val updated = parts.getOrNull(2)?.toLongOrNull() ?: 0L
        return ReadingProgress(chapter.coerceAtLeast(0), block.coerceAtLeast(0), updated)
    }

    private fun progressKey(uri: String) = stringPreferencesKey("progress_${digest(uri)}")

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(24)

    private companion object {
        val FONT_SIZE = intPreferencesKey("font_size")
        val LINE_HEIGHT = androidx.datastore.preferences.core.floatPreferencesKey("line_height")
        val THEME = stringPreferencesKey("theme")
        val PARAGRAPH_SPACING = intPreferencesKey("paragraph_spacing")
        val MARGIN = intPreferencesKey("margin")
        val FIRST_LINE_INDENT = booleanPreferencesKey("first_line_indent")
        val SHOW_FOOTER = booleanPreferencesKey("show_footer")
    }
}
