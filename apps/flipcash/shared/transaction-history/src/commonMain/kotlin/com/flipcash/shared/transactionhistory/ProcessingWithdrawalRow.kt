package com.flipcash.shared.transactionhistory

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.shared.transactionhistory.generated.resources.Res as TxRes
import com.flipcash.shared.transactionhistory.generated.resources.label_activity_processing
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_withdrawal
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.theme.CodeTheme
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * A withdrawal this device sent whose end isn't known yet. [amount] is null when it can't be read,
 * and [startedAt] is null when the record carries no readable time: the row then says "Processing"
 * alone, never a date it made up.
 */
data class ProcessingWithdrawal(val amount: Fiat?, val startedAt: Instant?)

/**
 * The Money tab's row for a withdrawal in flight (4.5): "Withdrawal" / "Processing · Today". Drawn from
 * this device's own record, so it shows before the feed lists anything. Inert, since there is no feed
 * entry to open.
 */
@Composable
internal fun ProcessingWithdrawalRow(
    withdrawal: ProcessingWithdrawal,
    modifier: Modifier = Modifier,
    now: Instant = Clock.System.now(),
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
) {
    val processing = stringResource(TxRes.string.label_activity_processing)
    val subtitle = withdrawal.startedAt
        ?.let { startedAt -> moneyActivitySubtitle(processing, activityDay(startedAt, now, timeZone).label(startedAt, now, timeZone)) }
        ?: processing

    MoneyActivityRowLayout(
        title = stringResource(TxRes.string.title_activity_withdrawal),
        subtitle = subtitle,
        modifier = modifier.fillMaxWidth().testTag("money_processing_withdrawal"),
        avatar = { TransactionAvatarImage(TransactionAvatar.TokenIcon(Token.usdf)) },
        amount = {
            withdrawal.amount?.let {
                Text(
                    text = it.inDisplayCurrency().formatted(extraPrefix = "-"),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textMain,
                    maxLines = 1,
                )
            }
        },
    )
}
