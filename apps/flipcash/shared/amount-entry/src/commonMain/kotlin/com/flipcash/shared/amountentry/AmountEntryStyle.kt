package com.flipcash.shared.amountentry

import com.flipcash.app.core.ui.ConfirmationStyle
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat

data class AmountEntryStyle(
    val actionLabel: AmountEntryLabel,
    val actionStyle: ConfirmationStyle = ConfirmationStyle.Button,
    val infoHint: (maxFormatted: String) -> String = { "" },
    val overMaxHint: (maxFormatted: String) -> String = { "" },
    val belowMinHint: ((minFormatted: String) -> String)? = null,

    /**
     * Whether the floor is a rule or a suggestion. When true the confirm action stays inert until
     * the entry clears [minimumAmount], instead of accepting it and rejecting it afterwards.
     *
     * Independent of [belowMinHint]: a flow can enforce the floor silently, explain it in prose
     * elsewhere on the screen, or do both.
     */
    val requireMinimum: Boolean = false,
    val standingHint: StandingHint = StandingHint.Ceiling,

    /**
     * How a bound reads inside the hints. Null keeps [Fiat.formatted]; a flow whose amounts name
     * their currency elsewhere (a `$` that could be US or Canadian) supplies its own wording.
     */
    val boundText: ((Fiat) -> String)? = null,

    /**
     * The field prefix for an entry in a given currency, in place of that currency's own symbol.
     * Null, or a null result, keeps the symbol.
     */
    val symbolFor: ((CurrencyCode) -> String?)? = null,
) {
    /**
     * Which bound the resting hint describes when the entry has both a floor and a ceiling.
     * Errors are unaffected — an amount outside either bound still reports the bound it broke.
     */
    enum class StandingHint {
        /** "Enter up to $X" — the usual guidance, since the ceiling is what most flows constrain. */
        Ceiling,

        /**
         * "Minimum tip $X" — for flows where the floor is the rule the user is likely to break and
         * the ceiling is incidental (a tip chat's ceiling is just the sender's own balance).
         */
        Floor,
    }
}
