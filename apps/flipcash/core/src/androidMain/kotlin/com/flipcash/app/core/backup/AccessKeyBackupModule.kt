package com.flipcash.app.core.backup

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.flipcash.libs.coroutines.DispatcherProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object AccessKeyBackupCoordinatorModule {
    @Provides
    @Singleton
    fun provideAccessKeyBackupCoordinator(
        store: AccessKeyBackupStore,
        holdStore: AccessKeyHoldStore,
        topUps: AccessKeyTopUpCheck,
        dispatchers: DispatcherProvider,
    ): AccessKeyBackupCoordinator = AccessKeyBackupCoordinator(
        store = store,
        scope = CoroutineScope(SupervisorJob() + dispatchers.IO),
        holdStore = holdStore,
        topUps = topUps,
    )
}

@Module
@InstallIn(SingletonComponent::class)
internal object PushPromptModule {
    @Provides
    @Singleton
    fun providePushPromptStore(@ApplicationContext context: Context): PushPromptStore =
        DataStorePushPromptStore(context)

    @Provides
    @Singleton
    fun provideFirstMessagePushAsk(
        store: PushPromptStore,
        coordinator: AccessKeyBackupCoordinator,
    ): FirstMessagePushAsk = FirstMessagePushAsk(
        store = store,
        allowsPushAsk = { coordinator.state.value.allowsPushAsk },
    )

    @Provides
    @Singleton
    fun provideNotificationsCardModel(store: PushPromptStore): NotificationsCardModel =
        NotificationsCardModel(store = store, now = System::currentTimeMillis)

    /** The chat delegates see only the observer; the host in the app takes the ask itself. */
    @Provides
    fun provideMessageSendObserver(ask: FirstMessagePushAsk): MessageSendObserver = ask
}

/**
 * Reports each app foreground to the coordinator (spec B5). It listens to the process lifecycle,
 * not a screen's resume, so a permission dialog or the system screenshot UI does not count.
 */
@Singleton
class AccessKeyBackupForeground @Inject constructor(
    private val coordinator: AccessKeyBackupCoordinator,
    private val dispatchers: DispatcherProvider,
) {
    private var started = false

    /** Safe to call more than once. */
    fun start() {
        if (started) return
        started = true
        CoroutineScope(SupervisorJob() + dispatchers.Main).launch {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = coordinator.appDidBecomeActive()
            })
        }
    }
}
