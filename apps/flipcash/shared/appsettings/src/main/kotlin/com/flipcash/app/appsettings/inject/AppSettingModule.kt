package com.flipcash.app.appsettings.inject

import android.content.Context
import com.flipcash.app.appsettings.AppSettingsController
import com.flipcash.app.appsettings.AppearanceStore
import com.flipcash.app.appsettings.internal.DataStoreAppearanceStore
import com.flipcash.app.appsettings.internal.InternalAppSettingsController
import com.flipcash.app.appsettings.internal.InternalTrustedWebsites
import com.flipcash.app.appsettings.internal.setApplicationNightMode
import com.flipcash.app.core.links.TrustedWebsites
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.libs.coroutines.DispatcherProvider
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

@Module
@InstallIn(SingletonComponent::class)
object AppSettingModule {
    @Provides
    @Singleton
    fun providesAppSettingsController(
        @ApplicationContext context: Context,
        dispatchers: DispatcherProvider,
    ): AppSettingsController = InternalAppSettingsController(context, dispatchers)

    @Provides
    @Singleton
    fun providesAppearanceStore(
        @ApplicationContext context: Context,
        dispatchers: DispatcherProvider,
        featureFlags: FeatureFlagController,
    ): AppearanceStore = DataStoreAppearanceStore(
        featureFlags = featureFlags,
        scope = CoroutineScope(SupervisorJob() + dispatchers.IO),
        syncNightMode = context::setApplicationNightMode,
        // Not preferencesDataStoreFile(): that directory is restored from cloud backup.
        produceFile = { File(context.noBackupFilesDir, DataStoreAppearanceStore.FILE_NAME) },
    )

    @Provides
    @Singleton
    fun providesTrustedWebsites(
        @ApplicationContext context: Context,
        dispatchers: DispatcherProvider,
    ): TrustedWebsites = InternalTrustedWebsites(
        scope = CoroutineScope(SupervisorJob() + dispatchers.IO),
        produceFile = { context.preferencesDataStoreFile(InternalTrustedWebsites.FILE_NAME) },
    )
}