package com.flipcash.app.auth

import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyFunding
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.UserManager
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.utils.base58
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Follows the signed-in account and its balance for the [AccessKeyBackupCoordinator]. On each
 * account change it opens that account's record first, then starts collecting its balance, so a
 * balance can never be written against the previous account.
 */
@Singleton
class AccessKeyBackupSession @Inject constructor(
    private val userManager: UserManager,
    private val tokenCoordinator: TokenCoordinator,
    private val coordinator: AccessKeyBackupCoordinator,
    private val analytics: AccessKeyBackupAnalytics,
    private val flags: FeatureFlagController,
    dispatchers: DispatcherProvider,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.Default)
    private var started = false

    /** Safe to call more than once. */
    fun start() {
        if (started) return
        started = true
        // A request payment's refresh reads the server, never the cached balance, which can still
        // be the top-up seen before the spend.
        coordinator.setBalanceRefresher {
            if (tokenCoordinator.refresh()) withDebugFunding(tokenCoordinator.currentFundingHoldings()) else null
        }
        scope.launch { analytics.run() }
        scope.launch {
            userManager.state
                .map { it.accountId?.base58 }
                .distinctUntilChanged()
                .collectLatest { owner ->
                    coordinator.open(owner)
                    if (owner != null) {
                        combine(
                            tokenCoordinator.fundingHoldings,
                            tokenCoordinator.serverLoads,
                            flags.observe(FeatureFlag.TreatAccessKeyBackupAsFunded),
                        ) { holdings, serverLoads, treatAsFunded ->
                            // The debug flag stands in for a funded, loaded account.
                            val loaded = serverLoads > 0 || treatAsFunded
                            (if (treatAsFunded) holdings + DebugFundedHolding else holdings) to loaded
                        }.collect { (holdings, loaded) -> coordinator.balanceDidChange(holdings, loaded) }
                    }
                }
        }
    }

    private suspend fun withDebugFunding(holdings: List<AccessKeyFunding.Holding>) =
        if (flags.get(FeatureFlag.TreatAccessKeyBackupAsFunded)) holdings + DebugFundedHolding else holdings

    private companion object {
        /** What the debug flag adds: exactly the Dollars minimum, so it is funded at the threshold. */
        val DebugFundedHolding = AccessKeyFunding.Holding(Mint.usdf.base58(), AccessKeyFunding.UsdfMinQuarks)
    }
}
