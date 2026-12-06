package com.flipcash.app.core.backup

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** The flow a post-transaction push ask comes from (spec B2). */
enum class PushAskOrigin {
    /** Any transaction other than Add Money. */
    Transaction,

    /** Add Money, which is held back while the account owes a backup. */
    AddMoney,
}

/** The priority rule between the Access Key prompt and every push ask (spec B5). */
object PushAskGate {

    /**
     * Whether a push ask may show: never while the Access Key prompt is pending or showing, and not
     * again until the app next comes to the foreground after it completes.
     */
    fun allows(isBackupPromptPending: Boolean, isAwaitingForegroundAfterPrompt: Boolean): Boolean =
        !isBackupPromptPending && !isAwaitingForegroundAfterPrompt

    /**
     * Whether the notifications card may show (spec B5): only the pending or showing prompt hides it.
     * The wait for the next foreground holds asks, not the card, which waits on its own cadence.
     */
    fun allowsCard(isBackupPromptPending: Boolean): Boolean = !isBackupPromptPending

    /**
     * Whether an Add Money flow may ask (spec B2): not while the account owes a backup, since that
     * deposit is what makes the prompt due.
     */
    fun allowsAddMoneyAsk(owesBackup: Boolean, allowsPushAsk: Boolean): Boolean =
        allowsPushAsk && !owesBackup
}

/** When the "Notifications are off" card may show (spec B4). Times are epoch milliseconds. */
data class NotificationsCardCadence(
    /** The wait after the first observed denial. */
    val afterDenial: Duration,
    /** The wait after each dismissal. */
    val afterDismissal: Duration,
) {

    /** The earliest moment the card may show for a denial first observed at [deniedAt] and a last dismissal at [dismissedAt]. */
    fun dueAt(deniedAt: Long, dismissedAt: Long?): Long {
        val afterDenialDue = deniedAt + afterDenial.inWholeMilliseconds
        if (dismissedAt == null) return afterDenialDue
        return maxOf(afterDenialDue, dismissedAt + afterDismissal.inWholeMilliseconds)
    }

    /** Whether the card shows at [now]: notifications off, push asks allowed, and the cadence due. */
    fun isVisible(
        notificationsEnabled: Boolean,
        deniedAt: Long?,
        dismissedAt: Long?,
        allowsPushAsk: Boolean,
        now: Long,
    ): Boolean {
        if (notificationsEnabled || !allowsPushAsk || deniedAt == null) return false
        return dueAt(deniedAt, dismissedAt) <= now
    }

    companion object {
        /** Release cadence: 3 days after the first observed denial, 7 days after each dismissal. */
        val Standard = NotificationsCardCadence(afterDenial = 3.days, afterDismissal = 7.days)

        /** The beta flag's cadence: 3 minutes and 7 minutes. */
        val Debug = NotificationsCardCadence(afterDenial = 3.minutes, afterDismissal = 7.minutes)

        /** The denial time to store after observing notifications: the first observed denial is kept. */
        fun recordingDenial(stored: Long?, notificationsEnabled: Boolean, now: Long): Long? {
            if (stored != null || notificationsEnabled) return stored
            return now
        }
    }
}
