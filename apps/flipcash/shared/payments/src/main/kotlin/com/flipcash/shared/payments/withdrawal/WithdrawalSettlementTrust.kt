package com.flipcash.shared.payments.withdrawal

import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Optional

/** What a new withdrawal may draw on now, for the amount screen and the card to follow. */
enum class WithdrawalAvailability {
    /** Dollars already held. Selling another currency first is paused. */
    DollarsOnly,

    /** Dollars, and sales of other currencies into them. */
    All,
}

/**
 * Whether the server being talked to is known to credit a sale to the seller's Dollars before it reports
 * that sale finalised, and to answer GetSwap and GetTokenAccountInfos from the one database that did both.
 * A sale's Dollars can only be proven on such a server, and nothing it answers says whether it is one.
 *
 * Saying so only lets [WithdrawalExecutor] try the proof. It skips none of its checks.
 */
fun interface WithdrawalSettlementTrust {
    fun attested(): Boolean

    /** What the app ships with: withdrawals that need a sale stay paused. */
    data object Unattested : WithdrawalSettlementTrust {
        override fun attested(): Boolean = false
    }
}

/**
 * An optional hook that lets a debug build vouch for the server it runs against.
 *
 * Nothing binds it in a release build, so the app there always gets [WithdrawalSettlementTrust.Unattested]. A
 * binding is read each time trust is asked, not once, so it can only hold while its own condition does.
 */
fun interface WithdrawalSettlementTrustOverride {
    fun attested(): Boolean
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WithdrawalSettlementTrustOverrideModule {
    @BindsOptionalOf
    abstract fun withdrawalSettlementTrustOverride(): WithdrawalSettlementTrustOverride
}

/** On its own, so a build that runs its own server can bind [WithdrawalSettlementTrustOverride] and nothing else. */
@Module
@InstallIn(SingletonComponent::class)
object WithdrawalSettlementTrustModule {
    @Provides
    fun provideWithdrawalSettlementTrust(
        override: Optional<WithdrawalSettlementTrustOverride> = Optional.empty(),
    ): WithdrawalSettlementTrust {
        val hook = override.orElse(null) ?: return WithdrawalSettlementTrust.Unattested
        return WithdrawalSettlementTrust { hook.attested() }
    }
}
