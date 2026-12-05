package com.flipcash.app.core.backup

/** The Access Key backup rules (spec A1, A2) as pure functions, so the Swift and Kotlin copies share vectors. */
object AccessKeyBackupPolicy {

    /**
     * The record after the one-time upgrade migration: an account that started in Group Money and
     * has nothing stored owes a backup; everything else is left as it is.
     */
    fun migrated(stored: AccessKeyBackupRecord?, startedInGroupMoney: Boolean): AccessKeyBackupRecord? {
        if (stored != null || !startedInGroupMoney) return stored
        return AccessKeyBackupRecord.Required
    }

    /**
     * The record after a balance update: a positive settled balance latches funding. Funding stays
     * latched when the balance returns to zero.
     */
    fun funded(record: AccessKeyBackupRecord?, holdsBalance: Boolean): AccessKeyBackupRecord? {
        if (record != AccessKeyBackupRecord.Required || !holdsBalance) return record
        return AccessKeyBackupRecord.RequiredFunded
    }

    /**
     * Whether the account is owed the prompt: not backed up, and funded once. Only account creation
     * and the A1 migration store a record that owes a backup.
     */
    fun isEligible(record: AccessKeyBackupRecord?): Boolean =
        record == AccessKeyBackupRecord.RequiredFunded

    /** What is on screen when the prompt asks whether it may present. */
    data class Surface(
        /** The Groups tab root with nothing pushed or presented over it. */
        val isGroupsRootIdle: Boolean,
        /** A sheet is open. The overlay would sit under it, so the prompt waits for it to close. */
        val hasOpenPresentation: Boolean,
        /** A payment is settling or a processing screen is showing. */
        val isSettling: Boolean,
    ) {
        companion object {
            /** A surface that allows nothing, for before the first report from the shell. */
            val Unknown = Surface(isGroupsRootIdle = false, hasOpenPresentation = true, isSettling = true)
        }
    }

    /**
     * Whether an eligible prompt presents now: at the Groups root while in use, or over whatever
     * screen the app restored to when a foreground armed it, never over a settling payment.
     */
    fun shouldPresent(isEligible: Boolean, isForegroundArmed: Boolean, surface: Surface): Boolean {
        if (!isEligible || surface.isSettling || surface.hasOpenPresentation) return false
        return isForegroundArmed || surface.isGroupsRootIdle
    }
}
