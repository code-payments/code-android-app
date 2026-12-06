package com.flipcash.shared.payments.request

import com.flipcash.app.core.backup.AccessKeyTopUpCheck
import com.flipcash.app.core.backup.KeptTopUp
import com.flipcash.app.onramp.CoinbaseOrders
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import com.getcode.solana.keys.Mint
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton
import com.getcode.utils.base58 as base58Owner

/**
 * Settles a top-up kept for an Access Key hold's request when no pay flow is waiting on it (spec
 * step 3, "Timed out"): its Dollars are in the balance (the baseline plus 98% of the order, as
 * [CollectionTopUp] checks), or Coinbase says the order failed. Either clears the record. A pay flow
 * holding the request's lock settles it itself, so the check answers pending and leaves it.
 *
 * Owners are the account id in base58, as the coordinator opens them; request ids are hex.
 */
@OptIn(ExperimentalStdlibApi::class)
@Singleton
internal class KeptTopUpCheck internal constructor(
    private val signedInOwner: () -> String?,
    private val store: CollectionFundingStore,
    private val locks: CollectionTopUpLocks,
    /** The Dollars balance in USD micros, freshly fetched; null when the fetch failed. */
    private val dollarsMicros: suspend () -> Long?,
    /** Whether Coinbase reports the order failed; null when the lookup failed. */
    private val orderFailed: suspend (orderId: String) -> Boolean?,
    private val now: () -> Long,
) : AccessKeyTopUpCheck {

    @Inject
    constructor(
        userManager: UserManager,
        store: CollectionFundingStore,
        locks: CollectionTopUpLocks,
        tokenCoordinator: TokenCoordinator,
        orders: CoinbaseOrders,
    ) : this(
        signedInOwner = { userManager.accountId?.base58Owner },
        store = store,
        locks = locks,
        dollarsMicros = { if (tokenCoordinator.refresh()) tokenCoordinator.currentBalance(Mint.usdf).quarks else null },
        orderFailed = { orders.hasFailed(it) },
        now = System::currentTimeMillis,
    )

    override suspend fun check(owner: String, requestId: String): KeptTopUp {
        if (!signedIn(owner)) return KeptTopUp.Pending
        val id: ID = runCatching { requestId.hexToByteArray().toList() }.getOrNull() ?: return KeptTopUp.None
        return try {
            locks.tryWithLock(id) { settle(owner, id) } ?: KeptTopUp.Pending
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A store or lookup that throws can't rule the top-up out.
            KeptTopUp.Pending
        }
    }

    private suspend fun settle(owner: String, id: ID): KeptTopUp {
        val record = store.readPendingTopUp(id)
        // The store reads the signed-in account's records, so a switch mid-read says nothing about this one.
        if (!signedIn(owner)) return KeptTopUp.Pending
        record ?: return KeptTopUp.None
        val dollars = dollarsMicros()
        val observedAt = now()
        if (!signedIn(owner)) return KeptTopUp.Pending
        val outcome = when {
            dollars != null && record.landedIn(dollars) -> KeptTopUp.Landed(observedAt)
            orderFailed(record.orderId) == true -> KeptTopUp.Failed
            else -> return KeptTopUp.Pending
        }
        if (!signedIn(owner)) return KeptTopUp.Pending
        store.clearPendingTopUp(id)
        return outcome
    }

    private fun signedIn(owner: String) = signedInOwner() == owner
}
