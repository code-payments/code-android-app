package com.flipcash.app.core.withdrawal

import com.getcode.libs.parcelable.Parcelable
import com.getcode.libs.parcelable.Parcelize
import com.getcode.navigation.flow.FlowStep
import com.getcode.navigation.flow.LegacyFlowStep
import com.getcode.solana.keys.Mint
import kotlinx.serialization.Serializable

/** [Dollars] selects Withdraw v2. Only same-mint withdrawals use the nested flow. */
@Serializable
sealed interface WithdrawalStep : FlowStep, Parcelable {
    @Parcelize
    @Serializable
    data object Dollars : WithdrawalStep

    @Parcelize
    @Serializable
    data class Amount(val mint: Mint) : WithdrawalStep

    @Parcelize
    @Serializable
    data object Destination : WithdrawalStep

    @Parcelize
    @Serializable
    data object Confirmation : WithdrawalStep

    // Old task bundles must still unmarshal before the outer route can select v2.
    // Neither step has a screen or a caller.
    @Parcelize
    @Serializable
    data object UsdcInformational : WithdrawalStep, LegacyFlowStep {
        override fun migrated(): FlowStep? = null
    }

    @Parcelize
    @Serializable
    data object SelectToken : WithdrawalStep, LegacyFlowStep {
        override fun migrated(): FlowStep? = null
    }
}

/** USDC and the wallet's Dollars both withdraw through the USDF to USDC swap. */
val Mint.isDollarWithdrawal: Boolean get() = this == Mint.usdf || this == Mint.usdc
