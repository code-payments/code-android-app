package com.flipcash.shared.amountentry

data class AmountEntryConfig(
    val hint: AmountEntryHint = AmountEntryHint.None,
    val canConfirm: Boolean = false,
    val action: AmountEntryAction,
    /** Replaces the entered currency's symbol on the amount field. Null keeps the symbol. */
    val symbolOverride: String? = null,
)
