package com.qgming.zlib.feature.reader

import android.content.Context
import com.qgming.zlib.core.reader.ReaderDocumentFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ReaderModule {

    /** Copies opened documents into the app cache next to the metadata reader's own cache. */
    @Provides
    @Singleton
    fun readerDocumentFactory(@ApplicationContext context: Context): ReaderDocumentFactory =
        ReaderDocumentFactory(context, context.cacheDir)
}
