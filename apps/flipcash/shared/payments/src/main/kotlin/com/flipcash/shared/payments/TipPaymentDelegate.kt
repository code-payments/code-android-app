package com.flipcash.shared.payments

import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.ResolvedUserFlags
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.controllers.ResolverController
import com.flipcash.services.models.TipAction
import com.flipcash.services.models.TipOrigin
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.buildTipDmPaymentMetadata
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.SendLimit
import com.getcode.opencode.model.financial.Token
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min
import kotlin.time.Duration.Companion.seconds

/**
 * The tip-DM payment domain: sending cash to a user id and the tippable-amount bounds (min preset,
 * max = send-limit ∧ balance) that an amount entry gates on.
 *
 * The user-id counterpart to [ContactPaymentDelegate] (phone number, contact-DM metadata). Shared by
 * the out-of-chat tip flow ([com.flipcash.shared.tipping.TippingCoordinator], which surfaces these
 * amounts through its selection state) and the in-chat send (a tip DM opened in the messenger, whose
 * amount entry drives its "Swipe to Tip" label and minimum off these). [send] performs no UI or
 * navigation — the caller owns send state, error presentation, and any post-send navigation.
 */
@Singleton
class TipPaymentDelegate @Inject constructor(
    private val resolverController: ResolverController,
    private val transactionController: TransactionController,
    private val tokenCoordinator: TokenCoordinator,
    private val chatCoordinator: ChatCoordinator,
    private val exchange: Exchange,
    private val userManager: UserManager,
    private val userFlags: UserFlagsCoordinator,
    private val chatIdGenerator: ChatIdGenerator = ChatIdGenerator(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The server tip presets resolved for the user's current preferred currency: the [minimum]
     * tippable amount and the suggested [tiers] (low / medium / high). Region-matched once and shared
     * by [tipPresets] and [minTipAmount] so both stay consistent. Null until presets resolve.
     *
     * Derived from the server-provided per-region [com.flipcash.services.models.TipPresets] (via
     * [UserFlagsCoordinator]) and the preferred currency: selects the presets whose region matches
     * that currency (region is an ISO 4217 currency code), falls back to the USD presets, and — when
     * the server provides no presets at all — to the built-in [DEFAULT_USD_PRESETS], localized to the
     * preferred currency.
     */
    private val resolvedPresets: StateFlow<ResolvedPresets?> = combine(
        userFlags.resolvedFlags,
        // Drive off the preferred rate (a StateFlow that always emits its current value) rather than
        // observePreferredCurrency() — which can be an empty flow, and combine()'d with the hot
        // resolvedFlags that never completes would hang forever. Re-derives when the region changes.
        exchange.observePreferredRate(),
    ) { flags, rate -> presetsFor(flags, rate) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private fun presetsFor(flags: ResolvedUserFlags, rate: Rate): ResolvedPresets {
        val presets = flags.tipPresets.effectiveValue
        val preferred = rate.currency
        val (currency, matched) =
            presets.firstOrNull { it.region.equals(preferred.name, ignoreCase = true) }
                ?.let { preferred to it }
                ?: presets.firstOrNull { it.region.equals(CurrencyCode.USD.name, ignoreCase = true) }
                    ?.let { CurrencyCode.USD to it }
                ?: return defaultPresets(preferred)

        return ResolvedPresets(
            minimum = Fiat(fiat = matched.minimum, currencyCode = currency),
            tiers = listOf(matched.low, matched.medium, matched.high)
                .map { amount -> Fiat(fiat = amount, currencyCode = currency) },
        )
    }

    /**
     * The user's suggested tip amounts — the low / medium / high tiers in the preferred currency,
     * shown as preset chips. See [resolvedPresets].
     */
    val tipPresets: StateFlow<List<Fiat>> =
        resolvedPresets.map { it?.tiers.orEmpty() }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * The largest tippable amount, in the user's preferred currency: the smaller of the
     * per-transaction send limit and the selected token's balance — mirroring the give/cash/send
     * amount entries. Null until limits/balance/rate are known. The amount entry surfaces it as an
     * "enter up to" hint and blocks amounts above it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val maxTipAmount: StateFlow<Fiat?> =
        combine(
            transactionController.limits,
            tokenCoordinator.observeSelectedTokenMint()
                .flatMapLatest { mint -> tokenCoordinator.balanceForToken(mint) },
            exchange.observePreferredRate(),
        ) { limits, balance, rate ->
            val balanceInLocal = balance.convertingTo(rate)
            val sendLimit = limits?.sendLimitFor(rate.currency) ?: SendLimit.Zero
            Fiat(min(sendLimit.nextTransaction, balanceInLocal.toDouble()), rate.currency)
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The smallest tippable amount — the presets' [com.flipcash.services.models.TipPresets.minimum]
     * in the user's preferred currency. This is the dedicated minimum, NOT the lowest tier (`low`),
     * which typically sits above it. Null until presets resolve.
     *
     * The regional floor, which applies to a recipient who has set no minimum of their own — an
     * amount entry asks [minimumTipFor] for the floor to enforce, not this.
     */
    val minTipAmount: StateFlow<Fiat?> =
        resolvedPresets.map { it?.minimum }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The floor for the tip that *opens* a DM with [recipient]: the fee they charge to be written
     * to, expressed in the sender's preferred currency, or the regional [minTipAmount] when they
     * charge none — the server applies its own default in that case, and that preset is what it is.
     *
     * The fee is stored in whatever currency the recipient set it in, so it is converted through USD
     * to the currency the sender is entering in. A missing rate for either side falls back to the
     * preset rather than stating a floor in a currency the entry isn't using. A fee below the preset
     * also falls back to it, since every tip carries the regional minimum and the server would deny
     * the fee for it.
     */
    fun startChattingFee(recipient: UserProfile?): Flow<Fiat?> =
        combine(minTipAmount, exchange.observePreferredRate()) { preset, rate ->
            openingFee(recipient, preset, rate)
        }

    /** Read current flags and rates at submission, even if collectors have not resumed. */
    fun startChattingFeeNow(recipient: UserProfile?): Fiat? {
        val rate = exchange.preferredRate
        return openingFee(recipient, presetsFor(userFlags.currentFlags(), rate).minimum, rate)
    }

    private fun openingFee(recipient: UserProfile?, preset: Fiat?, rate: Rate): Fiat? {
        val fee = recipient?.minDmChatInitFee
        val stated = fee?.inCurrency(rate.currency) ?: return preset
        return if (preset != null && fee.isBelow(preset, stated)) preset else stated
    }

    /**
     * The floor for a tip to [userId]. The fee buys the conversation, so only the tip that opens it
     * pays [startChattingFee]; once a DM with them exists, every tip after it sits on the system
     * [minTipAmount] like any other.
     */
    fun minimumTipFor(userId: ID, recipient: UserProfile?): Flow<Fiat?> = flow {
        val opensTheChat = chatCoordinator.getChatId(userId).isFailure
        emitAll(if (opensTheChat) startChattingFee(recipient) else minTipAmount)
    }

    /**
     * Whether [amount] exceeds the per-transaction send limit for its currency — the amount entry
     * gates on this before committing. Balance is enforced separately at send time; false when no
     * limit is known for the currency.
     */
    fun exceedsSendLimit(amount: Fiat): Boolean {
        val limit = transactionController.limits.value?.sendLimitFor(amount.currencyCode) ?: return false
        return amount.toDouble() > limit.nextTransaction
    }

    /**
     * A send refused because the account signed in is not the one whose money [send] was handed,
     * or stopped being it before the payment left. Nothing was sent.
     */
    class PayerChanged : IllegalStateException("The paying account is no longer signed in")

    /**
     * Sends [verifiedFiat] of [token] from [source] to the user identified by [userId] as a tip DM:
     * derives the canonical tip chat, resolves the recipient's on-chain owner, attaches tip-DM app
     * metadata, transfers, debits the local balance, and syncs the chat feed. [origin] records
     * where the payment was initiated (a profile vs. an in-chat send); [action] is the verb the
     * server renders for it ("Tipped" vs "Sent") and is always explicit — see [TipAction]. Returns
     * the canonical tip [ChatId] (for message reload / navigation), or null if it couldn't be
     * derived.
     */
    suspend fun send(
        userId: ID,
        verifiedFiat: VerifiedFiat,
        token: Token,
        source: AccountCluster,
        origin: TipOrigin,
        action: TipAction,
        expectedChatId: ChatId? = null,
        beforeTransfer: (suspend () -> Boolean)? = null,
        onTransferStart: (() -> Unit)? = null,
    ): Result<ChatId?> =
        transfer(
            userId, verifiedFiat, token, source, origin, action, expectedChatId,
            beforeSubmit = {
                if (beforeTransfer != null && !beforeTransfer()) {
                    throw IllegalStateException("transfer no longer permitted")
                }
            },
            commit = { onTransferStart?.invoke() },
            guarded = false,
        )

    /**
     * [beforeSubmit] may suspend. [commit] checks consent again synchronously before transfer.
     * Either can throw to abort. Success returns before local balance and chat updates.
     */
    suspend fun sendGuarded(
        userId: ID,
        verifiedFiat: VerifiedFiat,
        token: Token,
        source: AccountCluster,
        origin: TipOrigin,
        action: TipAction,
        expectedChatId: ChatId? = null,
        commit: () -> Unit = {},
        beforeSubmit: suspend () -> Unit,
    ): Result<ChatId?> =
        transfer(userId, verifiedFiat, token, source, origin, action, expectedChatId, beforeSubmit, commit, guarded = true)

    private suspend fun transfer(
        userId: ID,
        verifiedFiat: VerifiedFiat,
        token: Token,
        source: AccountCluster,
        origin: TipOrigin,
        action: TipAction,
        expectedChatId: ChatId?,
        beforeSubmit: suspend () -> Unit,
        commit: () -> Unit,
        guarded: Boolean,
    ): Result<ChatId?> {
        // TransactionController refuses a price without its proof; refusing it here, before
        // [commit], keeps a caller from treating that refusal as money that may have moved.
        if (verifiedFiat.verifiedState == null) {
            return Result.failure(IllegalStateException("No verified state"))
        }
        // Read before anything suspends: the account asked to pay, and the key its money is under.
        // The id alone is not enough, since the same id can come back holding another key.
        val payer = userManager.accountId
        val funds = source.authorityPublicKey
        fun stillPayer() = userManager.accountId == payer && userManager.accountCluster?.authorityPublicKey == funds
        if (payer == null || !stillPayer()) return Result.failure(PayerChanged())

        val canonicalChatId = chatCoordinator.generateChatId(userId = userId).getOrNull()
        if (expectedChatId != null && canonicalChatId != expectedChatId) {
            return Result.failure(IllegalStateException("tip DM id is not the expected chat"))
        }
        val appMetadataBytes = buildTipDmPaymentMetadata(
            chatId = canonicalChatId,
            origin = origin,
            action = action,
        )

        val resolved = if (guarded) {
            withTimeoutOrNull(RESOLVE_TIMEOUT) { resolverController.resolve(userId = userId) }
                ?: return Result.failure(IllegalStateException("Recipient lookup timed out"))
        } else {
            resolverController.resolve(userId = userId)
        }
        val sent = resolved.mapCatching { destination ->
            beforeSubmit()
            // Nothing suspends from here to the transfer: what commit accepts is what is paid, and
            // the account still signed in is the one whose money it is. Checked before commit too,
            // so a caller's commit never records a payment that is about to be refused.
            if (!stillPayer()) throw PayerChanged()
            commit()
            if (!stillPayer()) throw PayerChanged()
            transactionController.directTransfer(
                amount = verifiedFiat,
                token = token,
                source = source,
                destinationOwner = destination,
                appMetadata = appMetadataBytes,
            ).getOrThrow()
            canonicalChatId
        }
        if (sent.isFailure) return sent

        // The money has moved: nothing from here may report the payment as failed.
        if (guarded) {
            scope.launch { settle(payer, token, verifiedFiat, canonicalChatId) }
        } else {
            settle(payer, token, verifiedFiat, canonicalChatId)
        }
        return sent
    }

    private suspend fun settle(payer: ID?, token: Token, verifiedFiat: VerifiedFiat, chatId: ChatId?) {
        if (userManager.accountId == payer) {
            bestEffort { tokenCoordinator.subtract(token, verifiedFiat.localFiat) }
        }
        if (userManager.accountId == payer) syncChat(chatId)
    }

    private suspend fun syncChat(chatId: ChatId?) = bestEffort {
        if (chatId != null) {
            chatCoordinator.loadMessages(chatId)
        } else {
            // New conversation — server just created the DM chat.
            // Sync the feed so it appears in the contact list.
            chatCoordinator.refreshFeed()
        }
    }

    /** Runs a local update, throwing only when the caller itself has been cancelled. */
    private suspend fun bestEffort(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            trace("local state after a payment failed to update - ${e.message}")
        }
    }

    /**
     * Recipients of a start-chat payment that is out, or went out with no answer and may have
     * landed, per signed-in account. Held here rather than by the profile that paid, so closing the
     * profile and opening it again cannot offer the same fee a second time.
     */
    private val startChatHolds = MutableStateFlow<Set<StartChatHold>>(emptySet())

    /** A start-chat payment from [owner] to [recipient] that must not be made twice. */
    data class StartChatHold(val owner: ID, val recipient: ID)

    /**
     * Claims [hold] before anything awaits. False when it is already held, by this profile or any
     * other: a payment to them is out or may have landed.
     */
    fun claimStartChat(hold: StartChatHold): Boolean {
        while (true) {
            val held = startChatHolds.value
            if (hold in held) return false
            if (startChatHolds.compareAndSet(held, held + hold)) return true
        }
    }

    /** Lets [hold] go: the payment was stopped before a transfer, or the server refused it. */
    fun releaseStartChat(hold: StartChatHold) {
        startChatHolds.update { it - hold }
    }

    /**
     * The DM [hold]'s payment opens: derived from its owner, not whoever is signed in now, so an
     * account switch while the payment is out cannot point it at another account's DM.
     */
    fun startChatDm(hold: StartChatHold): ChatId =
        chatIdGenerator.generate(ChatType.TIP_DM, hold.owner, hold.recipient)

    /**
     * Keeps [hold] until the DM the payment opens has members, which is also when the profile
     * stops offering the fee, then lets it go. Runs here, so it outlives the profile that paid.
     * A DM that never shows keeps the hold: the transfer may have landed.
     */
    fun settleStartChatOnDm(hold: StartChatHold) {
        scope.launch {
            chatCoordinator.observeMembers(startChatDm(hold)).first { it.isNotEmpty() }
            releaseStartChat(hold)
        }
    }

    /** The recipients [owner] holds a start-chat payment to. Empty when no one is signed in. */
    fun startChatHolds(owner: ID?): Flow<Set<ID>> =
        startChatHolds.map { holds ->
            if (owner == null) emptySet() else holds.filter { it.owner == owner }.mapTo(mutableSetOf()) { it.recipient }
        }.distinctUntilChanged()

    /**
     * This amount in [target], routed through USD — the only rate every currency has. Null when
     * either leg has no rate, which is the caller's cue to fall back rather than mix currencies.
     *
     * Rounds up because the result is a fee floor: half-up can state one below the fee, which the
     * client then accepts and the server denies.
     */
    private fun Fiat.inCurrency(target: CurrencyCode): Fiat? {
        if (currencyCode == target) return this
        val usd = exchange.rateToUsd(currencyCode)?.let { convertingTo(it) } ?: return null
        if (target == CurrencyCode.USD) return usd.roundedUp()
        return exchange.rateFor(target)?.let { usd.convertingTo(it).roundedUp() }
    }

    /**
     * Whether this fee, [stated] in the entry currency, falls short of the regional [minimum]. The
     * minimum is in the entry currency or is the USD fallback row; a fee that can't be priced in USD
     * keeps its own floor and the server remains the authority.
     */
    private fun Fiat.isBelow(minimum: Fiat, stated: Fiat): Boolean = when (minimum.currencyCode) {
        stated.currencyCode -> stated < minimum
        currencyCode -> this < minimum
        CurrencyCode.USD -> exchange.rateToUsd(currencyCode)?.let { convertingTo(it).rounded() < minimum } ?: false
        else -> false
    }

    /**
     * The built-in fallback presets — the [DEFAULT_USD_MINIMUM] and [DEFAULT_USD_PRESETS] tiers (in
     * USD), localized to [preferred] via the current exchange rate when the user isn't on USD. Leaves
     * the amounts in USD if no rate is available for the preferred currency.
     */
    private fun defaultPresets(preferred: CurrencyCode): ResolvedPresets {
        fun localize(amount: Double, rate: Rate?): Fiat {
            val usd = Fiat(fiat = amount, currencyCode = CurrencyCode.USD)
            return rate?.let { usd.convertingTo(it).rounded() } ?: usd
        }

        val rate = if (preferred == CurrencyCode.USD) null else exchange.rateFor(preferred)
        return ResolvedPresets(
            minimum = localize(DEFAULT_USD_MINIMUM, rate),
            tiers = DEFAULT_USD_PRESETS.map { localize(it, rate) },
        )
    }

    /**
     * The region-matched tip presets in a single currency: the dedicated [minimum] tippable amount and
     * the suggested [tiers] (low / medium / high) shown as preset chips. Resolved once so [tipPresets]
     * and [minTipAmount] stay consistent.
     */
    private data class ResolvedPresets(
        val minimum: Fiat,
        val tiers: List<Fiat>,
    )

    companion object {
        /** How long a payment that can be called off waits to find the recipient. */
        private val RESOLVE_TIMEOUT = 10.seconds

        /** Fallback tip amounts (USD) used when the server provides no presets. */
        private val DEFAULT_USD_PRESETS = listOf(5.0, 10.0, 20.0)

        /** Fallback minimum tip (USD) used when the server provides no presets. */
        private const val DEFAULT_USD_MINIMUM = 1.0
    }
}
