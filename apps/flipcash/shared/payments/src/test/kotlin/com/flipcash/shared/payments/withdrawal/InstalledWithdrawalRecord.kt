package com.flipcash.shared.payments.withdrawal

import com.getcode.solana.keys.base58

/**
 * The text 36d0ec036c wrote for [attempt]: `started`, `authorization` (ten fields) with its `leg` rows, a `sell` row
 * of nine fields per sale and, once a send was made, a `send` row of two. Nothing here comes from today's codec, so a
 * later change to the codec cannot change what an upgrade test feeds it.
 */
@OptIn(ExperimentalStdlibApi::class)
internal fun installedRecord(attempt: WithdrawalAttempt): String = buildString {
    fun row(name: String, vararg fields: Any) = appendLine("$name=${fields.joinToString("|")}")
    val a = attempt.authorization
    appendLine("v2")
    row("started", attempt.startedAtMillis)
    row(
        "authorization", a.id, a.account, a.currency.name, a.amountMicros, a.fx.toRawBits(), a.grossUsdMicros,
        a.feeUsdMicros, a.dollarsUsdMicros, a.destination.base58(), a.destinationOwner.base58(),
    )
    for (leg in a.sells) {
        row("leg", leg.from.base58(), leg.quarks, leg.proceedsUsdMicros, leg.sellFeeBps ?: "none", leg.soldUsdMicros ?: "none")
    }
    for (sell in attempt.sells) {
        row(
            "sell", sell.from.base58(), sell.swapId.value.toByteArray().toHexString(),
            sell.fundingIntentId.toByteArray().toHexString(), sell.quarks, sell.proceedsUsdMicros, sell.heldQuarks,
            sell.dollarsUsdMicros, sell.state.name, sell.soldUsdMicros ?: "none",
        )
    }
    attempt.withdrawal?.let {
        row("send", it.swapId.value.toByteArray().toHexString(), it.fundingIntentId.toByteArray().toHexString())
    }
    append("end")
}
