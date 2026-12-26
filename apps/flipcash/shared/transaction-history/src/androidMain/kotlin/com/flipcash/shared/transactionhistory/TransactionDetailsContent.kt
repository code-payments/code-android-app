package com.flipcash.shared.transactionhistory

import org.jetbrains.compose.resources.stringResource as composeStringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.app.core.ui.ReceiptLineItem
import com.flipcash.app.core.ui.TokenIconWithName
import com.getcode.theme.CodeTheme
import com.getcode.theme.extraSmall
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonStyle
import androidx.compose.ui.unit.dp
import com.getcode.util.resources.icons.CentralIcon
import com.getcode.ui.core.unboundedClickable
import com.getcode.util.format
import java.util.Locale

/**
 * The transaction details screen (Figma 9708:105260) — what opens when an activity row, a feed
 * item, or a recents entry is tapped.
 *
 * Stateless: everything it draws is resolved in [TransactionDetails], so it renders identically
 * from live data and from a screenshot test.
 *
 * The header restates the entry the way the user would: the row's own avatar, then who or what it
 * was ("Sally The Streamer", "Withdraw"), then its other side where the heading hasn't already said
 * it ("In Person", "with Dollars" — see [TransactionSubtitles]), then how much and in which
 * direction, then when and in which token. The nav title stays the literal "Details", so the entry
 * has to name itself in the header rather than the bar.
 *
 * Cancelling is the bar's end action rather than a control at the foot of the scroll: it applies to
 * the whole entry, not to anything in the receipt, and putting it below a variable-length card
 * meant it landed in a different place on every kind — and sometimes below the fold.
 *
 * [iconOverride] threads through to the token images for previews and screenshot tests, where the
 * remote URL never resolves.
 */
@Composable
fun TransactionDetailsContent(
    details: TransactionDetails,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = { },
    onCopyId: () -> Unit = { },
    onViewInChat: () -> Unit = { },
    /** Opens the boosted message in its chat; the button shows whenever the entry boosted one. */
    onViewMessage: () -> Unit = { },
    /** Opens the request this payment paid a share of; shown when there is no boost. */
    onViewRequest: () -> Unit = { },
    /** The button opens the counterparty's profile rather than a chat, because no DM exists yet. */
    viewsProfile: Boolean = false,
    onCancel: () -> Unit = { },
    iconOverride: @Composable ((Any?) -> Any?) = { it },
) {
    // A withdrawal's Details carry only what the feed does: no exchange rate, token quantity or
    // id, and a title that names it.
    val isWithdrawal = details.kind == TransactionKind.Withdraw
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CodeTheme.colors.backgroundMain),
    ) {
        AppBarWithTitle(
            title = stringResource(
                if (isWithdrawal) R.string.title_txnDetails_withdrawalDetails else R.string.title_txnDetails
            ),
            titleAlignment = Alignment.CenterHorizontally,
            onBackIconClicked = onBack,
            endContent = {
                if (details.canCancel) {
                    Text(
                        modifier = Modifier
                            .unboundedClickable(onClick = onCancel)
                            .padding(horizontal = CodeTheme.dimens.grid.x2),
                        text = stringResource(R.string.action_txnDetails_cancel),
                        style = CodeTheme.typography.textMedium,
                        color = CodeTheme.colors.error,
                    )
                }
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(bottom = CodeTheme.dimens.grid.x6),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        ) {
            Header(details = details, iconOverride = iconOverride)

            if (isWithdrawal) {
                WithdrawalCard(details = details)
            } else {
                DetailCard(details = details)
                IdCard(id = details.id, onCopyId = onCopyId)
            }

            if (details.boostedReaction != null) {
                FlipcashButton(
                    modifier = Modifier.fillMaxWidth(),
                    text = stringResource(R.string.action_txnDetails_viewMessage),
                    style = FlipcashButtonStyle.Filled05,
                    onClick = onViewMessage,
                )
            } else if (details.requestedPayment != null) {
                FlipcashButton(
                    modifier = Modifier.fillMaxWidth(),
                    text = stringResource(R.string.action_txnDetails_viewRequest),
                    style = FlipcashButtonStyle.Filled05,
                    onClick = onViewRequest,
                )
            } else if (details.canViewInChat) {
                FlipcashButton(
                    modifier = Modifier.fillMaxWidth(),
                    text = stringResource(
                        if (viewsProfile) R.string.action_txnDetails_viewProfile
                        else R.string.action_txnDetails_viewInChat
                    ),
                    style = FlipcashButtonStyle.Filled05,
                    onClick = onViewInChat,
                )
            }
        }
    }
}

/**
 * Two stacked blocks, as Figma 9708:117414 draws them: who or what it was, then how much and when.
 * Lines sit one grid step apart within a block and two between them, which is why this is a pair of
 * nested columns rather than one evenly-spaced stack — the wider gap either side of the amount is
 * what separates the two facts.
 *
 * Image sizes come off [com.getcode.theme.Dimensions.staticGrid] so the avatar and the icons keep
 * their size across width classes; the gaps around them come off the responsive `grid`, like the
 * rest of the screen's spacing.
 */
@Composable
private fun Header(
    details: TransactionDetails,
    modifier: Modifier = Modifier,
    iconOverride: @Composable ((Any?) -> Any?) = { it },
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = CodeTheme.dimens.grid.x3),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        ) {
            TransactionAvatarImage(
                avatar = details.avatar,
                size = CodeTheme.dimens.staticGrid.x16,
                showBadge = false,
                iconOverride = iconOverride,
            )

            // A person-to-person entry is titled by the person; everything else by what it was.
            Text(
                text = details.heading?.takeIf { it.isNotBlank() }
                    ?: composeStringResource(details.kind.headingRes),
                style = CodeTheme.typography.textLarge,
                color = CodeTheme.colors.textMain,
                textAlign = TextAlign.Center,
            )

            // The other side of the movement, for the kinds whose heading doesn't already carry
            // it — see [TransactionSubtitles].
            details.subtitle?.takeIf { it.isNotBlank() }?.let { subtitle ->
                Text(
                    text = subtitle,
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                    // A boost's sentence can carry a long group name; two lines, then the tail goes.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        ) {
            details.amount?.let { amount ->
                Text(
                    text = amount.inDisplayCurrency()
                        .formatted(extraPrefix = details.signedAmountPrefix?.ifBlank { null }),
                    style = CodeTheme.typography.displaySmall,
                    color = CodeTheme.colors.textMain,
                )
            }

            // When, and in which token — the mint is what "$20.00" alone never says.
            Row(
                horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = formatActivityTimestamp(details.timestamp),
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textSecondary,
                )
                details.token?.let { token ->
                    // A drawn dot, not a "•" glyph: the glyph's size and its offset from the
                    // baseline are the font's to decide, and the design wants a small circle
                    // centred on the line.
                    Box(
                        modifier = Modifier
                            .size(CodeTheme.dimens.staticGrid.x1)
                            .background(CodeTheme.colors.textSecondary, CircleShape),
                    )
                    TokenIconWithName(
                        token = token,
                        imageSize = CodeTheme.dimens.staticGrid.x3,
                        iconOverride = iconOverride,
                        textStyle = CodeTheme.typography.textSmall,
                        textColor = CodeTheme.colors.textSecondary,
                        spacing = CodeTheme.dimens.grid.x1,
                    )
                }
            }
        }
    }
}

/**
 * The receipt rows. A non-financial entry (unknown metadata, no amount) has no currency, rate or
 * token quantity to state, so the card collapses to when-and-what-state rather than showing empty
 * rows.
 */
@Composable
private fun DetailCard(details: TransactionDetails, modifier: Modifier = Modifier) {
    DetailsCard(modifier = modifier) {
        details.exchangeRate?.let {
            ReceiptLineItem(
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.label_txnDetails_exchangeRate),
                amount = String.format(Locale.US, "%.6f", it),
            )
        }
        ReceiptLineItem(
            modifier = Modifier.fillMaxWidth(),
            label = stringResource(R.string.label_txnDetails_date),
            amount = details.timestamp.format("M/d/yyyy h:mm a"),
        )
        details.tokenAmount?.let {
            ReceiptLineItem(
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.label_txnDetails_tokens),
                amount = it,
            )
        }
        // Where it went, or where it came from. Shortened to its two ends, like the id above it.
        details.account?.let { account ->
            ReceiptLineItem(
                modifier = Modifier.fillMaxWidth(),
                label = composeStringResource(account.direction.labelRes),
                amount = account.shortAddress,
            )
        }
        details.fee?.let {
            ReceiptLineItem(
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.label_txnDetails_fee),
                amount = it.inDisplayCurrency().formatted(),
            )
        }
        details.received?.let {
            ReceiptLineItem(
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.label_txnDetails_received),
                amount = it.inDisplayCurrency().formatted(),
            )
        }
        ReceiptLineItem(
            modifier = Modifier.fillMaxWidth(),
            label = stringResource(R.string.label_txnDetails_status),
            amount = composeStringResource(details.status.labelRes),
        )
    }
}

/**
 * A withdrawal's rows: its status, when, and the amount entered, then the fee and the amount sent
 * only when the entry carries them. "Processing" is the word for a pending one, and the result row
 * is the mapper's to leave out until the swap has confirmed.
 */
@Composable
private fun WithdrawalCard(details: TransactionDetails, modifier: Modifier = Modifier) {
    DetailsCard(modifier = modifier) {
        ReceiptLineItem(
            modifier = Modifier.fillMaxWidth(),
            label = stringResource(R.string.label_txnDetails_status),
            amount = if (details.status == TransactionStatus.Pending) {
                stringResource(R.string.label_activity_processing)
            } else {
                composeStringResource(details.status.labelRes)
            },
        )
        ReceiptLineItem(
            modifier = Modifier.fillMaxWidth(),
            label = stringResource(R.string.label_txnDetails_date),
            amount = details.timestamp.format("MMM d, yyyy '·' h:mm a"),
        )
        details.amount?.let {
            ReceiptLineItem(
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.label_txnDetails_withdrawalAmount),
                amount = it.inDisplayCurrency().formatted(),
            )
        }
        details.fee?.let {
            ReceiptLineItem(
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.label_txnDetails_fee),
                amount = it.inDisplayCurrency().formatted(),
            )
        }
        details.received?.let {
            ReceiptLineItem(
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.label_txnDetails_amountSent),
                amount = it.inDisplayCurrency().formatted(),
            )
        }
    }
}

/**
 * The entry's id, in its own card so the copy control has an obvious target. The id is long and
 * meaningless to read, so it middle-ellipsizes — both ends stay legible, which is what someone
 * eyeballing it against a support ticket actually compares.
 */
@Composable
private fun IdCard(id: String, onCopyId: () -> Unit, modifier: Modifier = Modifier) {
    DetailsCard(modifier = modifier.unboundedClickable(onClick = onCopyId)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.label_txnDetails_id),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )
            Text(
                modifier = Modifier.weight(1f),
                text = id,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                textAlign = TextAlign.End,
            )
            FlipcashIcon(
                icon = CentralIcon.squareBehindSquare1,
                contentDescription = stringResource(R.string.action_txnDetails_copyId),
                size = 16.dp,
                tint = CodeTheme.colors.textSecondary,
            )
        }
    }
}

/**
 * The panel both cards sit in (Figma 9708:117417) — a tint over the background and a small radius,
 * no outline: the cards are the only things on the background, so a border would draw a boundary
 * the fill already draws.
 */
@Composable
private fun DetailsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(CodeTheme.colors.backgroundRow, CodeTheme.shapes.extraSmall)
            .padding(CodeTheme.dimens.grid.x3),
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        content = content,
    )
}
