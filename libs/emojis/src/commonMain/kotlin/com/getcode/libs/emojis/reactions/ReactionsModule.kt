package com.getcode.libs.emojis.reactions

import com.flipcash.app.core.storage.PreferencesFiles
import com.flipcash.libs.coroutines.DispatcherProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ReactionsModule {

    @Provides
    @Singleton
    fun providesRecentReactionsStore(
        preferencesFiles: PreferencesFiles,
        owner: RecentReactionsOwner,
    ): RecentReactionsStore = DataStoreRecentReactionsStore(preferencesFiles, owner)

    @Provides
    @Singleton
    fun providesEmojiCatalogLoader(): EmojiCatalogLoader = EmojiCatalogLoader()

    @Provides
    @Singleton
    fun providesReactionEmojiCache(
        loader: EmojiCatalogLoader,
        dispatchers: DispatcherProvider,
    ): ReactionEmojiCache = ReactionEmojiCache(loader, dispatcher = dispatchers.Default)
}
