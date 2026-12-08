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
     * Whether the screen is a presentation point (spec A2): the Groups root with nothing presented
     * over it while in use, or whatever screen the app restored to when a foreground armed the
     * check. Never a settling payment or an open sheet.
     */
    fun atPresentationPoint(isForegroundArmed: Boolean, surface: Surface): Boolean {
        if (surface.isSettling || surface.hasOpenPresentation) return false
        return isForegroundArmed || surface.isGroupsRootIdle
    }
}
