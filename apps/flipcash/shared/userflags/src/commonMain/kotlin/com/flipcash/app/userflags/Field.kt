package com.flipcash.app.userflags

import org.jetbrains.compose.resources.StringResource
import com.flipcash.app.userflags.generated.resources.Res
import com.flipcash.app.userflags.generated.resources.hint_flag_billExchangeDataTimeout
import com.flipcash.app.userflags.generated.resources.hint_flag_messageDeleteWindow
import com.flipcash.app.userflags.generated.resources.hint_flag_messageEditWindow
import com.flipcash.app.userflags.generated.resources.hint_flag_minHolderAmount
import com.flipcash.app.userflags.generated.resources.hint_flag_minimumVersion
import com.flipcash.app.userflags.generated.resources.hint_flag_newCurrencyFeeAmount
import com.flipcash.app.userflags.generated.resources.hint_flag_newCurrencyPurchaseAmount
import com.flipcash.app.userflags.generated.resources.hint_flag_withdrawalFeeAmount
import com.flipcash.app.userflags.generated.resources.label_flag_billExchangeDataTimeout
import com.flipcash.app.userflags.generated.resources.label_flag_enableCoinbase
import com.flipcash.app.userflags.generated.resources.label_flag_messageDeleteWindow
import com.flipcash.app.userflags.generated.resources.label_flag_messageEditWindow
import com.flipcash.app.userflags.generated.resources.label_flag_minHolderAmount
import com.flipcash.app.userflags.generated.resources.label_flag_minimumVersion
import com.flipcash.app.userflags.generated.resources.label_flag_newCurrencyFeeAmount
import com.flipcash.app.userflags.generated.resources.label_flag_newCurrencyPurchaseAmount
import com.flipcash.app.userflags.generated.resources.label_flag_preferredProvider
import com.flipcash.app.userflags.generated.resources.label_flag_preferredUsdcLiquidityPool
import com.flipcash.app.userflags.generated.resources.label_flag_requireCoinbaseEmailVerification
import com.flipcash.app.userflags.generated.resources.label_flag_supportedOnRampProviders
import com.flipcash.app.userflags.generated.resources.label_flag_withdrawalFeeAmount
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.insert
import androidx.compose.ui.text.input.KeyboardType
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.flipcash.services.internal.model.thirdparty.OnRampType
import com.flipcash.services.internal.model.thirdparty.UsdcLiquidtyPool
import com.getcode.opencode.model.financial.Fiat
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

sealed class Field<Stored, Domain>(
    val preferenceKey: Preferences.Key<Stored>,
    val encode: (Domain) -> Stored,
    val decode: (Stored) -> Domain?,
    val label: StringResource,
    val hint: StringResource = label,
    val format: (Domain) -> String,
    val editFormat: (Domain) -> String = format,
    val editor: FieldEditor<Domain>,
    val inputTransformation: InputTransformation? = null,
    val outputTransformation: OutputTransformation? = null,
) {
    data object PreferredProvider : Field<String, OnRampProvider.Defined?>(
        stringPreferencesKey("override_preferred_provider"),
        encode = { it?.encode() ?: "None" },
        decode = { decodeOnRampProvider(it) },
        label = Res.string.label_flag_preferredProvider,
        format = { provider -> provider?.displayName() ?: "None" },
        editor = FieldEditor.SingleSelect(
            options = listOf(
                "Manual Deposit" to OnRampProvider.ManualDeposit,
                "Phantom" to OnRampProvider.Phantom,
                "Coinbase" to OnRampProvider.Coinbase(OnRampType.Virtual),
            )
        ),
    )

    data object SupportedProviders : Field<Set<String>, List<OnRampProvider.Defined>>(
        stringSetPreferencesKey("override_supported_providers"),
        encode = { providers -> providers.map { it.encode() }.toSet() },
        decode = { strings -> strings.mapNotNull { decodeOnRampProvider(it) } },
        format = { providers ->
            when (providers.size) {
                0 -> "None"
                1 -> providers.first().displayName()
                else -> "${providers.size} selected"
            }
        },
        label = Res.string.label_flag_supportedOnRampProviders,
        editor = FieldEditor.MultiSelect(
            options = listOf(
                "Manual Deposit" to OnRampProvider.ManualDeposit,
                "Phantom" to OnRampProvider.Phantom,
                "Coinbase" to OnRampProvider.Coinbase(OnRampType.Virtual),
            )
        )
    )

    /**
     * Whether Coinbase is offered as an on-ramp, whatever the server's supported providers say: the
     * Labs "Enable Coinbase" toggle writes it. Unset follows the providers; set, it wins (`false` hides
     * Coinbase from a US account, `true` offers it outside the US). It is not listed on the User Flags
     * screen, so Labs holds the one toggle.
     */
    data object CoinbaseOnRamp : Field<Boolean, Boolean>(
        booleanPreferencesKey("override_coinbase_on_ramp"),
        encode = { it },
        decode = { it },
        label = Res.string.label_flag_enableCoinbase,
        format = { if (it) "Yes" else "No" },
        editor = FieldEditor.SingleSelect(
            options = listOf("Yes" to true, "No" to false)
        ),
    )

    data object MinimumVersion : Field<Int, Int?>(
        intPreferencesKey("override_min_version"),
        encode = { it ?: 0 },
        decode = { it },
        label = Res.string.label_flag_minimumVersion,
        hint = Res.string.hint_flag_minimumVersion,
        format = { it.toString() },
        editor = FieldEditor.TextInput(
            keyboard = KeyboardType.Number,
            parse = { it.toIntOrNull() },
        ),
        inputTransformation = InputTransformation {
            if (!asCharSequence().all { it.isDigit() }) revertAllChanges()
        },
    )

    data object BillExchangeDataTimeout : Field<Long, Duration?>(
        longPreferencesKey("override_bill_timeout"),
        encode = { it?.inWholeMilliseconds ?: -1L },
        decode = { if (it < 0) null else it.milliseconds },
        label = Res.string.label_flag_billExchangeDataTimeout,
        hint = Res.string.hint_flag_billExchangeDataTimeout,
        format = { it?.let { "${it.inWholeSeconds}s" } ?: "None" },
        editFormat = { it?.inWholeSeconds?.toString() ?: "" },
        editor = FieldEditor.TextInput(
            keyboard = KeyboardType.Number,
            parse = { it.toLongOrNull()?.let { secs -> (secs * 1000).milliseconds } },
        ),
        inputTransformation = InputTransformation {
            if (!asCharSequence().all { it.isDigit() }) revertAllChanges()
        },
    )

    /**
     * Both message windows are entered in seconds, like the bill timeout above, because the values
     * worth testing are short: the point of overriding one is to watch a menu narrow while the
     * transcript is open, not to reproduce the server's hour.
     */
    data object MessageEditWindow : Field<Long, Duration?>(
        longPreferencesKey("override_message_edit_window"),
        encode = { it?.inWholeMilliseconds ?: -1L },
        decode = { if (it < 0) null else it.milliseconds },
        label = Res.string.label_flag_messageEditWindow,
        hint = Res.string.hint_flag_messageEditWindow,
        format = { it?.let { "${it.inWholeSeconds}s" } ?: "None" },
        editFormat = { it?.inWholeSeconds?.toString() ?: "" },
        editor = FieldEditor.TextInput(
            keyboard = KeyboardType.Number,
            parse = { it.toLongOrNull()?.let { secs -> (secs * 1000).milliseconds } },
        ),
        inputTransformation = InputTransformation {
            if (!asCharSequence().all { it.isDigit() }) revertAllChanges()
        },
    )

    data object MessageDeleteWindow : Field<Long, Duration?>(
        longPreferencesKey("override_message_delete_window"),
        encode = { it?.inWholeMilliseconds ?: -1L },
        decode = { if (it < 0) null else it.milliseconds },
        label = Res.string.label_flag_messageDeleteWindow,
        hint = Res.string.hint_flag_messageDeleteWindow,
        format = { it?.let { "${it.inWholeSeconds}s" } ?: "None" },
        editFormat = { it?.inWholeSeconds?.toString() ?: "" },
        editor = FieldEditor.TextInput(
            keyboard = KeyboardType.Number,
            parse = { it.toLongOrNull()?.let { secs -> (secs * 1000).milliseconds } },
        ),
        inputTransformation = InputTransformation {
            if (!asCharSequence().all { it.isDigit() }) revertAllChanges()
        },
    )

    data object NewCurrencyPurchaseAmount : Field<Long, Fiat>(
        longPreferencesKey("override_new_currency_amount"),
        encode = { it.quarks },
        decode = { Fiat(quarks = it) },
        label = Res.string.label_flag_newCurrencyPurchaseAmount,
        hint = Res.string.hint_flag_newCurrencyPurchaseAmount,
        format = { it.formatted(rule = Fiat.FormattingRule.Truncated) },
        editFormat = { it.formatted(showPrefix = false, rule = Fiat.FormattingRule.Truncated) },
        editor = FieldEditor.TextInput(
            keyboard = KeyboardType.Decimal,
            parse = { it.toDoubleOrNull()?.let { d -> Fiat(fiat = d) } },
        ),
        outputTransformation = OutputTransformation {
            if (length > 0) {
                insert(0, "$")
            }
        },
    )

    data object NewCurrencyFeeAmount : Field<Long, Fiat>(
        longPreferencesKey("override_new_fee_amount"),
        encode = { it.quarks },
        decode = { Fiat(quarks = it) },
        label = Res.string.label_flag_newCurrencyFeeAmount,
        hint = Res.string.hint_flag_newCurrencyFeeAmount,
        format = { it.formatted(rule = Fiat.FormattingRule.Truncated) },
        editFormat = { it.formatted(showPrefix = false, rule = Fiat.FormattingRule.Truncated) },
        editor = FieldEditor.TextInput(
            keyboard = KeyboardType.Decimal,
            parse = { it.toDoubleOrNull()?.let { d -> Fiat(fiat = d) } },
        ),
        outputTransformation = OutputTransformation {
            if (length > 0) {
                insert(0, "$")
            }
        },
    )

    data object WithdrawalFeeAmount : Field<Long, Fiat>(
        longPreferencesKey("override_withdrawal_fee_amount"),
        encode = { it.quarks },
        decode = { Fiat(quarks = it) },
        label = Res.string.label_flag_withdrawalFeeAmount,
        hint = Res.string.hint_flag_withdrawalFeeAmount,
        format = { it.formatted(rule = Fiat.FormattingRule.Truncated) },
        editFormat = { it.formatted(showPrefix = false, rule = Fiat.FormattingRule.Truncated) },
        editor = FieldEditor.TextInput(
            keyboard = KeyboardType.Decimal,
            parse = { it.toDoubleOrNull()?.let { d -> Fiat(fiat = d) } },
        ),
        outputTransformation = OutputTransformation {
            if (length > 0) {
                insert(0, "$")
            }
        },
    )

    data object PreferredUsdcOnRampLiquidityPool : Field<String, UsdcLiquidtyPool>(
        stringPreferencesKey("override_preferred_liquidity_pool"),
        encode = { it.name },
        decode = { runCatching { UsdcLiquidtyPool.valueOf(it) }.getOrNull() },
        label = Res.string.label_flag_preferredUsdcLiquidityPool,
        format = { provider -> provider.displayName() },
        editor = FieldEditor.SingleSelect(
            options = listOf(
                "Flipcash" to UsdcLiquidtyPool.Flipcash,
                "Coinbase" to UsdcLiquidtyPool.CoinbaseStableSwapper,
            )
        ),
    )

    data object RequireCoinbaseEmailVerification : Field<Boolean, Boolean>(
        booleanPreferencesKey("override_require_coinbase_email_verification"),
        encode = { it },
        decode = { it },
        label = Res.string.label_flag_requireCoinbaseEmailVerification,
        format = { if (it) "Yes" else "No" },
        editor = FieldEditor.SingleSelect(
            options = listOf("Yes" to true, "No" to false)
        ),
    )

    data object MinimumHolderAmountForLeaderboard : Field<Long, Fiat>(
        longPreferencesKey("override_min_holder_amount"),
        encode = { it.quarks },
        decode = { Fiat(quarks = it) },
        label = Res.string.label_flag_minHolderAmount,
        hint = Res.string.hint_flag_minHolderAmount,
        format = { it.formatted(rule = Fiat.FormattingRule.Truncated) },
        editFormat = { it.formatted(showPrefix = false, rule = Fiat.FormattingRule.Truncated) },
        editor = FieldEditor.TextInput(
            keyboard = KeyboardType.Decimal,
            parse = { it.toDoubleOrNull()?.let { d -> Fiat(fiat = d) } },
        ),
        outputTransformation = OutputTransformation {
            if (length > 0) {
                insert(0, "$")
            }
        },
    )
}

internal fun OnRampProvider.Defined.encode(): String = when (this) {
    is OnRampProvider.ManualDeposit -> "manual_deposit"
    is OnRampProvider.Phantom -> "phantom"
    is OnRampProvider.Coinbase -> "coinbase"
}

// String → single provider
internal fun decodeOnRampProvider(raw: String): OnRampProvider.Defined? = when (raw) {
    "manual_deposit" -> OnRampProvider.ManualDeposit
    "phantom" -> OnRampProvider.Phantom
    "coinbase" -> OnRampProvider.Coinbase(OnRampType.Virtual)
    else -> null
}

private fun OnRampProvider.Defined.displayName(): String = when (this) {
    is OnRampProvider.ManualDeposit -> "Manual Deposit"
    is OnRampProvider.Phantom -> "Phantom"
    is OnRampProvider.Coinbase -> "Coinbase"
}

private fun UsdcLiquidtyPool.displayName(): String = when (this) {
    UsdcLiquidtyPool.Unknown -> "Unknown"
    UsdcLiquidtyPool.Flipcash -> "Flipcash"
    UsdcLiquidtyPool.CoinbaseStableSwapper -> "Coinbase Stable Swapper"
}