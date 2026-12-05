package com.flipcash.app.session.internal

import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.flipcash.shared.transactionhistory.ActivityFeedUpdater
import com.flipcash.app.appsettings.AppSettingValue
import com.flipcash.app.appsettings.AppSettingsCoordinator
import com.flipcash.app.billing.BillingClient
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.blob.BlobStorageCoordinator
import com.flipcash.app.core.media.MediaUrlResolver
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.FeaturedGroupsStore
import com.flipcash.shared.chat.HostLobbies
import com.flipcash.shared.chat.chatListFeeds
import com.flipcash.shared.chat.hostedPrivateGroups
import com.flipcash.shared.chat.observeUnreadChatListCount
import com.flipcash.app.core.bill.Scannable
import com.flipcash.app.core.internal.bill.BillController
import com.flipcash.app.core.internal.updater.ProfileUpdater
import com.flipcash.app.core.tipping.TipCardOwner
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.session.BillOperations
import com.flipcash.app.session.CashLinkOperations
import com.flipcash.app.session.CodeScanOperations
import com.flipcash.app.session.DepositOperations
import com.flipcash.app.session.PutInWallet
import com.flipcash.app.session.SessionController
import com.flipcash.app.session.SessionState
import com.flipcash.app.session.TipCardOperations
import com.flipcash.app.session.internal.delegates.BillPresentationDelegate
import com.flipcash.app.session.internal.delegates.CashLinkDelegate
import com.flipcash.app.session.internal.delegates.CodeScanDelegate
import com.flipcash.app.session.internal.delegates.DepositDelegate
import com.flipcash.app.session.internal.delegates.GiftCardSharingDelegate
import com.flipcash.app.session.internal.delegates.TipCardDelegate
import com.flipcash.app.session.internal.toast.SessionToastController
import com.flipcash.app.shareable.ShareSheetController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.TokenUpdater
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.controllers.SettingsController
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.getcode.manager.BottomBarManager
import com.getcode.ui.core.RestrictionType
import com.getcode.utils.TraceType
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.trace
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/**
 * Thin orchestration shell that implements [SessionController] by composing six
 * focused delegates via Kotlin `by` interface delegation:
 *
 * | Delegate | Interface | Responsibility |
 * |----------|-----------|----------------|
 * | [com.flipcash.app.session.internal.delegates.BillPresentationDelegate] | [BillOperations] | Creating, presenting, and dismissing cash bills (and presenting resolved tip cards) |
 * | [com.flipcash.app.session.internal.delegates.CodeScanDelegate] | [CodeScanOperations] | QR/Kik-code scanning and grab attempts |
 * | [com.flipcash.app.session.internal.delegates.CashLinkDelegate] | [CashLinkOperations] | Cash-link claiming |
 * | [com.flipcash.app.session.internal.delegates.DepositDelegate] | [DepositOperations] | Deposit options and USDC sweep |
 * | [com.flipcash.app.session.internal.delegates.TipCardDelegate] | [TipCardOperations] | Resolving another user's tip card for presentation |
 * | [com.flipcash.app.session.internal.delegates.GiftCardSharingDelegate] | *(internal)* | "Send as Link" gift-card funding + share |
 *
 * **What lives here (and why):**
 * - **Event routing** — each delegate exposes a `Flow<Event>` (backed by a `Channel`); the `init` block
 *   collects all five and dispatches cross-delegate calls (e.g. scan-delegate's
 *   `BillReady` → `showBill`, bill-delegate's `SendAsLinkRequested` →
 *   `giftCardDelegate.shareGiftCard`). All cross-delegate wiring is visible in one
 *   place.
 * - **Lifecycle methods** — [onAppInForeground] / [onAppInBackground] are inherently
 *   cross-cutting (polling, billing, share-sheet, feed refresh) and stay on the shell.
 * - **Flow observers** — auth-state transitions, feature flags, network reconnects,
 *   and balance/token observations that update [SessionStateHolder].
 *
 * Delegates are fully self-contained after Hilt construction — no `lateinit`,
 * no `initialize()` calls, no post-construction wiring.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RealSessionController @Inject constructor(
    private val billDelegate: BillPresentationDelegate,
    private val scanDelegate: CodeScanDelegate,
    private val cashLinkDelegate: CashLinkDelegate,
    private val depositDelegate: DepositDelegate,
    private val giftCardDelegate: GiftCardSharingDelegate,
    private val tippingDelegate: TipCardDelegate,
    private val stateHolder: SessionStateHolder,
    private val billController: BillController,
    private val userManager: UserManager,
    private val accountController: AccountController,
    private val settingsController: SettingsController,
    private val feedCoordinator: ActivityFeedCoordinator,
    private val tokenUpdater: TokenUpdater,
    private val activityFeedUpdater: ActivityFeedUpdater,
    private val profileUpdater: ProfileUpdater,
    private val shareSheetController: ShareSheetController,
    private val toastController: SessionToastController,
    private val billingClient: BillingClient,
    private val tokenCoordinator: TokenCoordinator,
    private val contactCoordinator: ContactCoordinator,
    private val chatCoordinator: ChatCoordinator,
    private val featuredGroupsStore: FeaturedGroupsStore,
    private val blocklistCoordinator: BlocklistCoordinator,
    private val blobStorageCoordinator: BlobStorageCoordinator,
    private val mediaUrlResolver: MediaUrlResolver,
    private val hostLobbies: HostLobbies,
    networkObserver: NetworkConnectivityListener,
    featureFlagController: FeatureFlagController,
    appSettingsCoordinator: AppSettingsCoordinator,
    dispatchers: DispatcherProvider,
) : SessionController, BillOperations by billDelegate,
    CodeScanOperations by scanDelegate,
    CashLinkOperations by cashLinkDelegate,
    DepositOperations by depositDelegate,
    TipCardOperations by tippingDelegate {

    /**
     * Whether the authenticated refresh in [onAppInForeground] has already run for this stay in the
     * foreground. Atomic because its two callers are on different threads. Cleared by
     * [onAppInBackground] and by logout.
     */
    private val foregroundRefreshed = AtomicBoolean(false)

    private val scope = CoroutineScope(dispatchers.IO + SupervisorJob())

    /** In-flight feed catch-up, so a repeated foreground edge joins it instead of duplicating it. */
    private var feedCatchUpJob: Job? = null

    override val state: StateFlow<SessionState>
        get() = stateHolder.state

    init {
        // Collect delegate events and dispatch cross-delegate calls
        billDelegate.events
            .onEach { event ->
                when (event) {
                    is BillPresentationDelegate.Event.SendAsLinkRequested ->
                        giftCardDelegate.shareGiftCard(event.bill, event.owner)
                    is BillPresentationDelegate.Event.RefreshFeed ->
                        bringActivityFeedCurrent()
                }
            }.launchIn(scope)

        scanDelegate.events
            .onEach { event ->
                when (event) {
                    is CodeScanDelegate.Event.BillReady -> showBill(event.bill)
                    is CodeScanDelegate.Event.RefreshFeed -> bringActivityFeedCurrent()
                    is CodeScanDelegate.Event.CheckPendingFeed -> checkPendingItemsInFeed()
                    is CodeScanDelegate.Event.TipCardScanned ->
                        resolveTipCard(TipCardOwner.ById(event.userId))
                }
            }.launchIn(scope)

        // Tip card resolved (via scan or deeplink) → hand to the bill delegate to present.
        // Presentation is already balance-gated in TipCardDelegate, so an unaffordable
        // tip never reaches here (no card to dismiss).
        tippingDelegate.events
            .onEach { event ->
                when (event) {
                    is TipCardDelegate.Event.Present -> billDelegate.presentTipCard(event.card)
                }
            }.launchIn(scope)

        cashLinkDelegate.events
            .onEach { event ->
                when (event) {
                    is CashLinkDelegate.Event.BillReady -> showBill(event.bill)
                    is CashLinkDelegate.Event.RefreshFeed -> bringActivityFeedCurrent()
                    is CashLinkDelegate.Event.CheckPendingFeed -> checkPendingItemsInFeed()
                }
            }.launchIn(scope)

        giftCardDelegate.events
            .onEach { event ->
                when (event) {
                    is GiftCardSharingDelegate.Event.DismissBill -> dismissBill(event.action)
                    is GiftCardSharingDelegate.Event.RestartBillGrab ->
                        billDelegate.awaitBillGrab(event.bill, event.owner)
                    is GiftCardSharingDelegate.Event.RefreshFeed -> bringActivityFeedCurrent()
                }
            }.launchIn(scope)

        // handle auth state transitions: cleanup on logout, start polling on login
        userManager.state
            .map { it.authState }
            .distinctUntilChanged()
            .onEach { authState ->
                when {
                    authState is AuthState.LoggedOut -> {
                        // The next session's first foreground pass has to run, whatever this one did.
                        foregroundRefreshed.set(false)
                        stopPolling()
                        // The armed deposit wait and its bill belong to the account that left.
                        depositDelegate.endSession()
                        scope.launch { contactCoordinator.reset() }
                        scope.launch { chatCoordinator.teardown() }
                        featuredGroupsStore.reset()
                        // Blob download URLs are minted for the signed-in owner.
                        scope.launch { mediaUrlResolver.reset() }
                        stateHolder.reset()
                    }

                    authState is AuthState.Ready -> {
                        onAppInForeground()
                    }

                    authState.isAtLeastRegistered -> {
                        updateUserFlags()
                    }
                }
            }.launchIn(scope)

        userManager.state
            .map { it.isTimelockUnlocked }
            .onEach { stateHolder.update { it.copy(restrictionType = RestrictionType.TIMELOCK_UNLOCKED) } }
            .launchIn(scope)

        userManager.state
            .map { it.authState }
            .filter { it.isAtLeastRegistered }
            .distinctUntilChanged()
            .filter { userManager.state.value.flags?.requiresIapForRegistration == true }
            .onEach { billingClient.connect() }
            .launchIn(scope)

        userManager.state
            .map { it.authState }
            .filter { it.isAtLeastRegistered }
            .distinctUntilChanged()
            .flatMapLatest { chatCoordinator.observeUnreadConversations(ChatType.CONTACT_DM) }
            .distinctUntilChanged()
            .onEach { count -> stateHolder.update { it.copy(contactDmUnreadCount = count) } }
            .launchIn(scope)

        userManager.state
            .map { it.authState }
            .filter { it.isAtLeastRegistered }
            .distinctUntilChanged()
            .flatMapLatest {
                chatCoordinator.observeUnreadChatListCount(hostLobbies.state) { userManager.accountId }
            }
            .distinctUntilChanged()
            .onEach { count -> stateHolder.update { it.copy(chatListUnreadCount = count) } }
            .launchIn(scope)

        // The badge counts join requests, and nothing else loads a hosted group's lobby until Chats
        // is opened: no push says a request came in, so a host who never opens Chats would never
        // see one. Fetched as each hosted group first appears; the stream keeps them live after.
        userManager.state
            .map { it.authState }
            .filter { it.isAtLeastRegistered }
            .distinctUntilChanged()
            .flatMapLatest {
                // Per session, so signing back in fetches every lobby again after logout cleared them.
                chatCoordinator.chatListFeeds()
                    .map { feeds -> hostedPrivateGroups(feeds.main + feeds.archived, userManager.accountId).keys }
                    .runningFold(emptySet<ChatId>() to emptySet<ChatId>()) { (_, seen), hosted ->
                        (hosted - seen) to (seen + hosted)
                    }
            }
            .onEach { (added, _) -> added.forEach { chatId -> scope.launch { hostLobbies.load(chatId) } } }
            .launchIn(scope)

        // Preload the blob upload policy once registered so profile-photo selection can filter and
        // validate against it without a network round-trip. Cached in the BlobStorageCoordinator.
        userManager.state
            .map { it.authState }
            .filter { it.isAtLeastRegistered }
            .distinctUntilChanged()
            .onEach { blobStorageCoordinator.preloadPolicy() }
            .launchIn(scope)

        featureFlagController.observe(FeatureFlag.ShowNetworkState)
            .onEach { enabled -> stateHolder.update { it.copy(showNetworkOffline = enabled) } }
            .launchIn(scope)

        featureFlagController.observe(FeatureFlag.VibrateOnScan)
            .onEach { enabled -> stateHolder.update { it.copy(vibrateOnScan = enabled) } }
            .launchIn(scope)

        tokenCoordinator.tokenBalances
            .map { tokenCoordinator.hasGiveableBalance() }
            .distinctUntilChanged()
            .onEach { hasBalance -> stateHolder.update { it.copy(hasGiveableBalance = hasBalance) } }
            .launchIn(scope)

        tokenCoordinator.tokenBalances
            .map { tokenCoordinator.hasBalance() }
            .distinctUntilChanged()
            .onEach { hasBalance -> stateHolder.update { it.copy(hasBalance = hasBalance) } }
            .launchIn(scope)

        tokenCoordinator.tokens
            .onEach { tokens ->
                stateHolder.update { it.copy(tokens = tokens) }
            }.launchIn(scope)

        // Retry updateUserFlags when network is restored
        networkObserver.state
            .map { it.connected }
            .distinctUntilChanged()
            .filter { connected -> connected }
            .onEach {
                if (userManager.authState.isAtLeastRegistered) {
                    updateUserFlags()
                    depositDelegate.sweepIfNeeded()
                }
                // A foreground pass made offline failed at the call deadline, and the gate holds
                // it shut until the next return to the foreground. Rerun its fetches now instead.
                if (foregroundRefreshed.get()) {
                    linkForPaymentIfNeeded()
                    updateSettings()
                    checkPendingItemsInFeed()
                    bringActivityFeedCurrent()
                    refreshBlocklist()
                }
            }.launchIn(scope)
    }

    override fun onAppInForeground() {
        trace(
            tag = "Session",
            message = "onAppInForeground",
            type = TraceType.Process,
        )

        // Two callers: ON_RESUME from the composition, and the transition into AuthState.Ready. At
        // process start they race. Whichever arrives before auth resolves finds every call below
        // guarded by `canAccessAuthenticatedApis` and does nothing, so returning here changes
        // nothing except that it no longer counts as the pass -- but when auth resolves from cache
        // first, both arrive authenticated and everything below runs twice. Only two of the calls
        // below survive that on their own -- `poll()` is idempotent (see NetworkUpdater) and the
        // feed catch-up joins an in-flight one; the other seven just fetch again.
        if (!userManager.authState.canAccessAuthenticatedApis) return

        // Ahead of the pass, because this one has to run on every resume rather than once per stay
        // in the foreground. A cash link's Sharesheet is translucent: it pauses the activity
        // beneath it without ever stopping it, so `onAppInBackground` does not run and the pass is
        // still spent when the Sharesheet dismisses. Behind it, the resume that carries the user's
        // answer is exactly the one that gets skipped, and an unnoticed share leaves the gift card
        // unfunded. Checking costs nothing when no share is pending.
        shareSheetController.checkForShare()

        if (!foregroundRefreshed.compareAndSet(false, true)) return

        startPolling()
        depositDelegate.sweepIfNeeded()
        updateUserFlags()
        linkForPaymentIfNeeded()
        updateSettings()
        checkPendingItemsInFeed()
        bringActivityFeedCurrent()
        refreshBlocklist()
        if (userManager.authState.isAtLeastRegistered && userManager.state.value.flags?.requiresIapForRegistration == true) {
            billingClient.connect()
        }
    }

    override fun onAppInBackground() {
        // Reopens the pass for the next return to the foreground, which is what it is for.
        foregroundRefreshed.set(false)
        stopPolling()
        depositDelegate.cancelSweep()
        billingClient.disconnect()

        toastController.clear()

        val bill = billController.state.value.bill
        if (!shareSheetController.isCheckingForShare ||
            (bill != null && (bill as? Scannable.Payable)?.didReceive != true)) {
            BottomBarManager.clear()
            billController.cancelAwaitForGrab()
            dismissBill(PutInWallet)
        }
    }

    private fun startPolling() {
        if (userManager.authState.canAccessAuthenticatedApis) {
            // No `startIn` on the balances: this is the only thing that fetches them after login
            // (TokenCoordinator.onUserLoggedIn just hydrates Room, which is empty on a fresh
            // account). Only the *first* fetch for an account gates the wallet tab now -- the sync
            // state is persisted, so a later launch draws from the cache while this refreshes --
            // but that first one is still the login spinner, so it keeps its head start.
            tokenUpdater.poll(scope = scope, frequency = 20.seconds)
            activityFeedUpdater.poll(scope = scope, frequency = 60.seconds, startIn = 60.seconds)
            profileUpdater.poll(scope = scope, frequency = 60.seconds, startIn = 0.seconds)
        }
    }

    private fun stopPolling() {
        tokenUpdater.stop()
        activityFeedUpdater.stop()
        profileUpdater.stop()
    }

    private fun updateUserFlags() {
        if (userManager.authState.isAtLeastRegistered) {
            scope.launch {
                accountController.getUserFlags()
                    .onSuccess { flags ->
                        userManager.set(flags)
                        val currentState = userManager.authState
                        when {
                            flags.isRegistered && !currentState.canAccessAuthenticatedApis
                                    && currentState !is AuthState.Onboarding -> {
                                userManager.set(authState = AuthState.Ready)
                            }
                            currentState is AuthState.Onboarding -> {
                                val corrected = when (currentState.resumePoint) {
                                    AuthState.ResumePoint.PostAccessKey ->
                                        if (flags.requiresIapForRegistration)
                                            AuthState.ResumePoint.AccessKeyThenPurchase
                                        else currentState.resumePoint

                                    AuthState.ResumePoint.AccessKeyThenPurchase ->
                                        if (!flags.requiresIapForRegistration)
                                            AuthState.ResumePoint.PostAccessKey
                                        else currentState.resumePoint

                                    AuthState.ResumePoint.AccessKey -> currentState.resumePoint

                                    // Display-name entry follows the access key and is
                                    // unrelated to IAP correction — leave it unchanged.
                                    AuthState.ResumePoint.DisplayName -> currentState.resumePoint
                                }
                                if (corrected != currentState.resumePoint) {
                                    userManager.set(authState = currentState.copy(resumePoint = corrected))
                                }
                            }
                        }
                    }
            }
        }
    }

    private fun linkForPaymentIfNeeded() {
        if (userManager.authState.canAccessAuthenticatedApis) {
            contactCoordinator.linkForPaymentIfNeeded()
        }
    }

    private fun updateSettings() {
        if (userManager.authState.canAccessAuthenticatedApis) {
            scope.launch {
                settingsController.update()
            }
        }
    }

    private fun checkPendingItemsInFeed() {
        if (userManager.authState.canAccessAuthenticatedApis) {
            scope.launch {
                feedCoordinator.checkPendingMessagesForUpdates()
            }
        }
    }

    /**
     * Reconciles the activity feed with the server.
     *
     * [count] only bites on a cold cache, where [ActivityFeedCoordinator.fetchSinceLatest] seeds
     * the newest [count] rows; with anything cached it pages *forward* from the newest row and
     * takes whatever has happened since. So the size is really "how much history a fresh login
     * waits for before the wallet can draw" — and the wallet previews three rows. The default
     * covers the history screen's first page (it pages at 20) and leaves the rest to that screen's
     * own paging, rather than making every login pay for a hundred rows up front.
     *
     * Guarded against overlap because the four event-driven callers can fire while a catch-up is
     * still in flight — a scan and a cash-link redemption in the same second, say — and the second
     * one would otherwise duplicate the fetch rather than wait for it.
     */
    private fun bringActivityFeedCurrent(count: Int = FEED_CATCH_UP_PAGE) {
        if (!userManager.authState.canAccessAuthenticatedApis) return
        if (feedCatchUpJob?.isActive == true) return

        feedCatchUpJob = scope.launch {
            feedCoordinator.fetchSinceLatest(count)
        }
    }

    private fun refreshBlocklist() {
        if (userManager.authState.canAccessAuthenticatedApis) {
            scope.launch {
                blocklistCoordinator.refresh()
            }
        }
    }

    private companion object {
        /** Rows a fresh login seeds the activity feed with. See [bringActivityFeedCurrent]. */
        const val FEED_CATCH_UP_PAGE = 25
    }
}
