package com.flipcash.app.core.backup

/**
 * One account's Access Key backup state as this device stores it. A missing record reads as backed
 * up, so an account made before Group Money is never asked.
 */
enum class AccessKeyBackupRecord(val storedValue: String) {
    /**
     * Not backed up: the prompt is owed once the account holds the minimum funded amount. Funding
     * is read from the current balance, never stored.
     */
    Required("required"),

    /** Backed up. Never goes back to [Required]. */
    BackedUp("backed_up");

    /** Whether the account still owes a backup. */
    val needsBackup: Boolean
        get() = this != BackedUp

    companion object {
        /**
         * The record stored as [value]. The `required_funded` an earlier build wrote reads as
         * [Required], since funding is no longer stored.
         */
        fun fromStored(value: String?): AccessKeyBackupRecord? =
            if (value == "required_funded") Required else entries.firstOrNull { it.storedValue == value }
    }
}

/** How the backup was made, for the "Access Key Backed Up" event's `method`. */
enum class AccessKeyBackupMethod(val analyticsValue: String) {
    Photos("photos"),
    Screenshot("screenshot"),
    ScreenshotConfirmed("screenshot_confirmed"),
    Settings("settings"),
    Login("login"),
}
