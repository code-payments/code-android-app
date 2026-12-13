package com.flipcash.app

import android.app.Activity
import com.flipcash.app.internal.toast.LocalAndroidSystemToastController
import com.flipcash.app.internal.toast.AndroidSystemToastController
import android.content.Intent
import android.os.Bundle
import android.os.Process.killProcess
import android.os.Process.myPid
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.android.BuildConfig
import com.flipcash.app.appsettings.AppSettingsCoordinator
import com.flipcash.app.appsettings.AppearanceStore
import com.flipcash.app.appsettings.LocalAppearanceStore
import com.flipcash.app.appsettings.LocalAppSettings
import com.flipcash.app.bill.customization.BillPlaygroundController
import com.flipcash.app.bill.customization.LocalBillPlaygroundController
import com.flipcash.app.billing.BillingClient
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.contacts.LocalContactCoordinator
import com.flipcash.app.core.LocalUserManager
import com.flipcash.app.core.links.LocalTrustedWebsites
import com.flipcash.app.core.links.TrustedWebsites
import com.flipcash.app.core.media.LocalMediaUrlResolver
import com.flipcash.app.core.media.MediaUrlResolver
import com.flipcash.app.core.tipping.LocalTipCoordinator
import com.flipcash.app.core.toast.LocalToastController
import com.flipcash.app.core.toast.ToastController
import com.flipcash.app.core.verification.email.EmailCodeChannel
import com.flipcash.app.core.verification.email.LocalEmailCodeChannel
import com.flipcash.app.onramp.LocalCoinbaseOnRampController
import com.flipcash.app.onramp.CoinbaseOnRampController
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.featureflags.LocalFeatureFlags
import com.flipcash.app.internal.ui.App
import com.flipcash.app.internal.ui.applySystemBarsAppearance
import com.flipcash.app.internal.ui.showInStoredAppearance
import com.flipcash.app.internal.ui.systemIsDark
import com.flipcash.app.phone.LocalPhoneUtils
import com.flipcash.app.phone.PhoneUtils
import com.flipcash.app.router.LocalRouter
import com.flipcash.app.tokens.DepositWait
import com.flipcash.app.tokens.ui.LocalDepositWait
import com.flipcash.shared.chat.share.LocalPendingChatShares
import com.flipcash.shared.chat.share.PendingChatShares
import com.flipcash.shared.chat.ui.media.receiveChatShare
import com.flipcash.app.router.Router
import com.flipcash.app.session.LocalSessionController
import com.flipcash.app.session.SessionController
import com.flipcash.app.invite.InviteController
import com.flipcash.app.invite.LocalInviteController
import com.flipcash.app.shareable.LocalShareController
import com.flipcash.app.shareable.ShareSheetController
import com.flipcash.app.updates.AppUpdateController
import com.flipcash.app.updates.LocalAppUpdater
import com.flipcash.services.user.UserManager
import com.flipcash.shared.tipping.TippingCoordinator
import com.flipcash.app.analytics.LocalAnalytics
import com.getcode.opencode.compose.LocalExchange
import com.getcode.opencode.exchange.Exchange
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.SystemBarIconsState
import com.getcode.ui.testing.LocalUiTesting
import com.getcode.util.permissions.PermissionChecker
import com.getcode.util.permissions.ProvidePermissionChecker
import com.getcode.util.resources.LocalResources
import com.getcode.util.resources.LocalSystemSettings
import com.getcode.util.resources.ResourceHelper
import com.getcode.util.resources.SettingsHelper
import com.getcode.util.vibration.LocalVibrator
import com.getcode.util.vibration.Vibrator
import com.getcode.utils.network.LocalNetworkObserver
import com.getcode.utils.network.NetworkConnectivityListener
import dagger.hilt.android.AndroidEntryPoint
import dev.bmcreations.tipkit.engines.TipsEngine
import dev.theolm.rinku.compose.ext.Rinku
import javax.inject.Inject
import kotlin.system.exitProcess

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var resources: ResourceHelper

    @Inject
    lateinit var settingsHelper: SettingsHelper

    @Inject
    lateinit var tipsEngine: TipsEngine

    @Inject
    lateinit var networkObserver: NetworkConnectivityListener

    @Inject
    lateinit var vibrator: Vibrator

    @Inject
    lateinit var router: Router

    @Inject
    lateinit var userManager: UserManager

    @Inject
    lateinit var sessionController: SessionController

    @Inject
    lateinit var exchange: Exchange

    @Inject
    lateinit var billing: BillingClient

    @Inject
    lateinit var permissionChecker: PermissionChecker

    @Inject
    lateinit var shareController: ShareSheetController

    @Inject
    lateinit var inviteController: InviteController

    @Inject
    lateinit var appSettingsCoordinator: AppSettingsCoordinator

    @Inject
    lateinit var featureFlagController: FeatureFlagController

    @Inject
    lateinit var appearanceStore: AppearanceStore

    @Inject
    lateinit var analytics: FlipcashAnalytics

    @Inject
    lateinit var phoneUtils: PhoneUtils

    @Inject
    lateinit var billPlaygroundController: BillPlaygroundController

    @Inject
    lateinit var appUpdater: AppUpdateController

    @Inject
    lateinit var emailCodeChannel: EmailCodeChannel

    @Inject
    lateinit var contactCoordinator: ContactCoordinator

    @Inject
    lateinit var toastController: ToastController

    @Inject
    internal lateinit var systemToastController: AndroidSystemToastController

    @Inject
    lateinit var coinbaseOnRampController: CoinbaseOnRampController

    @Inject
    lateinit var tippingCoordinator: TippingCoordinator

    @Inject
    lateinit var mediaUrlResolver: MediaUrlResolver

    @Inject
    lateinit var trustedWebsites: TrustedWebsites

    @Inject
    lateinit var pendingChatShares: PendingChatShares

    @Inject
    lateinit var depositWait: DepositWait

    /** The system bars' icon requests; App applies them to the window. */
    private val systemBarIcons = SystemBarIconsState(appIsDark = true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleUncaughtException()
        // The system's appearance until the stored one is read, so the bar icons read on the launch
        // splash, which follows it too.
        applySystemBarsAppearance(lightStatusBarIcons = systemIsDark)
        // The same for the state, until the stored appearance is read.
        systemBarIcons.appIsDark = systemIsDark

        // Warm libphonenumber metadata off the main thread so the phone
        // verification / country picker screens are instant and never block
        // the UI thread building the country list.
        lifecycleScope.launch(Dispatchers.Default) { phoneUtils.ensureLoaded() }

        applyBetaFlagLaunchOverrides()

        // Only a fresh launch carries a share nobody has read yet. A recreated activity (rotation,
        // process restore) gets the same intent back with a saved state, and reading it again would
        // stage the share a second time.
        if (savedInstanceState == null) receiveShare(intent)

        // Nothing is composed or drawn until the stored appearance is read, so the first frame is in it.
        showInStoredAppearance(appearanceStore, systemBarIcons) {
            setContent {
                CompositionLocalProvider(
                    LocalResources provides resources,
                    LocalSystemSettings provides settingsHelper,
                    LocalNetworkObserver provides networkObserver,
                    LocalExchange provides exchange,
                    LocalAnalytics provides analytics,
                    LocalVibrator provides vibrator,
                    LocalRouter provides router,
                    LocalUserManager provides userManager,
                    LocalTrustedWebsites provides trustedWebsites,
                    LocalSessionController provides sessionController,
                    LocalShareController provides shareController,
                    LocalInviteController provides inviteController,
                    LocalAppSettings provides appSettingsCoordinator,
                    LocalFeatureFlags provides featureFlagController,
                    LocalAppearanceStore provides appearanceStore,
                    LocalPhoneUtils provides phoneUtils,
                    LocalBillPlaygroundController provides billPlaygroundController,
                    LocalAppUpdater provides appUpdater,
                    LocalEmailCodeChannel provides emailCodeChannel,
                    LocalContactCoordinator provides contactCoordinator,
                    LocalToastController provides toastController,
                    LocalAndroidSystemToastController provides systemToastController,
                    LocalCoinbaseOnRampController provides coinbaseOnRampController,
                    LocalTipCoordinator provides tippingCoordinator,
                    LocalMediaUrlResolver provides mediaUrlResolver,
                    LocalPendingChatShares provides pendingChatShares,
                    LocalDepositWait provides depositWait,
                    LocalUiTesting provides intent.getBooleanExtra(UI_TEST, false),
                    LocalSystemBarIcons provides systemBarIcons,
                ) {
                    ProvidePermissionChecker(permissionChecker) {
                        Rinku {
                            App(
                                tipsEngine = tipsEngine,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShare(intent)
    }

    /**
     * Takes images and text shared from another app (ACTION_SEND / ACTION_SEND_MULTIPLE) into
     * [pendingChatShares]; the app then shows the chat picker. Images are copied before anything
     * else, while this activity still holds the sender's read grant. Other intents are ignored.
     */
    private fun receiveShare(intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return
        // Before the copy starts, so the launch route is not chosen while the share is in flight.
        pendingChatShares.expectIncoming()
        lifecycleScope.launch {
            receiveChatShare(applicationContext, intent, pendingChatShares)
        }
    }

    /**
     * Test-only: enable beta flags passed as a launch argument, so flag-gated features
     * can be exercised in UI tests without toggling them in the Labs UI. Mirrors iOS's
     * `--beta-flags`. Debug/UI-test builds only.
     *
     *   launchApp:
     *     arguments:
     *       betaFlags: "coinbase_onramp_sandbox_enabled"
     *
     * The value is a comma-separated list of [FeatureFlag.key]s.
     *
     * `betaOverride: true` also turns on the beta override, which is otherwise reachable only
     * from Settings after sign-in. A key that names no flag, such as the removed
     * `group_money_ui_enabled`, is ignored.
     */
    private fun applyBetaFlagLaunchOverrides() {
        if (!BuildConfig.UI_TESTABLE) return
        // Maestro may pass the value as a boolean or a string extra.
        @Suppress("DEPRECATION")
        if (intent.extras?.get(BETA_OVERRIDE)?.toString() == "true") {
            featureFlagController.enableBetaFeatures()
        }
        intent.getStringExtra(BETA_FLAGS)
            .orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { key ->
                FeatureFlag.entries.firstOrNull { it.key == key }
                    ?.let { featureFlagController.set(it, true) }
            }
    }

    companion object {
        private const val UI_TEST = "isUiTest"
        private const val BETA_FLAGS = "betaFlags"
        private const val BETA_OVERRIDE = "betaOverride"
    }
}

private fun Activity.handleUncaughtException() {
    val crashedKey = "isCrashed"
    if (intent.getBooleanExtra(crashedKey, false)) return
    Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
        if (BuildConfig.DEBUG) throw throwable

        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra(crashedKey, true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
        finish()
        killProcess(myPid())
        exitProcess(2)
    }
}
