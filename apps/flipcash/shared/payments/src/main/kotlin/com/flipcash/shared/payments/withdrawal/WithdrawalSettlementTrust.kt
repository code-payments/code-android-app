package com.flipcash.shared.payments.withdrawal

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** What a new withdrawal may draw on now, for the amount screen and the card to follow. */
enum class WithdrawalAvailability {
    /** Dollars already held. Selling another currency first is paused. */
    DollarsOnly,

    /** Dollars, and sales of other currencies into them. */
    All,
}

/**
 * Whether the server being talked to credits a sale to the seller's Dollars before it reports that sale
 * finalised, and answers GetSwap and GetTokenAccountInfos from the one database that did both. A sale's
 * Dollars can only be proven on such a server, and nothing it answers says whether it is one.
 *
 * Saying so only lets [WithdrawalExecutor] try the proof. It skips none of its checks.
 */
fun interface WithdrawalSettlementTrust {
    fun attested(): Boolean

    /** What the app ships with: withdrawals that need a sale run, and each sale is still proven. */
    data object Attested : WithdrawalSettlementTrust {
        override fun attested(): Boolean = true
    }

    /** For a server that can't be vouched for: withdrawals that need a sale stop before the first one. */
    data object Unattested : WithdrawalSettlementTrust {
        override fun attested(): Boolean = false
    }
}

@Module
@InstallIn(SingletonComponent::class)
object WithdrawalSettlementTrustModule {
    @Provides
    fun provideWithdrawalSettlementTrust(): WithdrawalSettlementTrust = WithdrawalSettlementTrust.Attested
}
