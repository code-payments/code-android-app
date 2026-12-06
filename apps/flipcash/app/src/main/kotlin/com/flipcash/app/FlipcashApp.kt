package com.flipcash.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.crossfade
import com.flipcash.app.auth.AuthManager
import okio.Path.Companion.toOkioPath
import com.flipcash.app.core.android.ActivityProvider
import com.flipcash.shared.chat.media.ChatPhotoFetcher
import com.flipcash.shared.chat.media.ChatPhotoKeyer
import com.flipcash.app.currency.PreferredCurrencyController
import com.flipcash.app.bills.share.TipCodePreviewCache
import com.getcode.opencode.repositories.EventRepository
import com.getcode.utils.trace
import dev.bmcreations.phantom.connect.PhantomSdk
import com.flipcash.app.auth.AccessKeyBackupSession
import com.flipcash.app.core.backup.AccessKeyBackupForeground
import dagger.Lazy
import com.flipcash.app.messenger.LinkPreviewStartup
import com.flipcash.app.notifications.NotificationChannels
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class FlipcashApp : Application(), Configuration.Provider, SingletonImageLoader.Factory {

    /**
     * Held lazily, and resolved off the main thread in [onCreate].
     *
     * AuthManager sits on top of eighteen controllers and coordinators, and resolving it builds that
     * whole graph -- 130-180ms on the main thread, before the first frame, measured on an emulator.
     * None of it has to happen here: [AuthManager.init] only launches a coroutine, so the login state
     * resolves asynchronously either way.
     */
    @Inject
    lateinit var authManager: Lazy<AuthManager>

    /**
     * Resolved for their side effects rather than used here, so they are resolved off the main thread
     * alongside [authManager].
     */
    @Inject
    lateinit var eventRepository: Lazy<EventRepository>

    @Inject
    lateinit var preferredCurrencyController: Lazy<PreferredCurrencyController>

    @Inject
    lateinit var chatPhotoFetcher: Lazy<ChatPhotoFetcher.Factory>

    /**
     * Built at launch so the saved link previews are reading from the database before a chat opens,
     * not when the first one asks. Its init starts the read.
     */
    @Inject
    lateinit var linkPreviewStartup: Lazy<LinkPreviewStartup>

    /** Follows the signed-in account's Access Key backup record and balance. */
    @Inject
    lateinit var accessKeyBackupSession: Lazy<AccessKeyBackupSession>

    @Inject
    lateinit var accessKeyBackupForeground: Lazy<AccessKeyBackupForeground>

    @Inject
    lateinit var workerFactory: Lazy<HiltWorkerFactory>

    @Inject
    lateinit var activityProvider: ActivityProvider

    @Inject
    lateinit var tipCodePreviewCache: TipCodePreviewCache

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory.get())
            .build()


    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        PhantomSdk.init(this)
        startupScope.launch {
            NotificationChannels.createAll(this@FlipcashApp, NotificationManagerCompat.from(this@FlipcashApp))
            authManager.get().init()
            accessKeyBackupSession.get().start()
            accessKeyBackupForeground.get().start()
            eventRepository.get()
            preferredCurrencyController.get()
            linkPreviewStartup.get()
        }

        // Track the foreground Activity so the tip-code share preview can render offscreen.
        registerActivityLifecycleCallbacks(activityProvider)
        // Bound the on-disk footprint of cached share previews accumulated across sessions.
        tipCodePreviewCache.pruneOnStartup()

        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        trace("app onCreate end")
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .crossfade(true)
            .memoryCachePolicy(CachePolicy.ENABLED)
            // Use Coil's own disk cache as the single persistent image layer.
            //
            // NOTE: do NOT disable the disk cache here. Coil's NetworkFetcher derives the
            // request's Cache-Control from these policies: with diskCachePolicy(DISABLED)
            // it stamps `Cache-Control: no-cache, no-store` on every request, which makes
            // any HTTP cache (OkHttp's included) refuse to read *or* write the response —
            // so every image is fully re-downloaded on every launch. Keeping the disk
            // cache enabled lets Coil persist responses and serve them without a network
            // trip on subsequent cold starts.
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(50L * 1024 * 1024)
                    .build()
            }
            // Treat cached blobs as immutable so we never re-download bytes we already hold (which
            // would flash the BlurHash again). The default strategy respects HTTP cache headers and
            // would revalidate/re-fetch the ephemeral, expiring download URLs; blobs are static.
            .components {
                add(ChatPhotoKeyer())
                add(chatPhotoFetcher.get())
                add(OkHttpNetworkFetcherFactory(cacheStrategy = { ImmutableBlobCacheStrategy }))
            }
            .build()
    }
}