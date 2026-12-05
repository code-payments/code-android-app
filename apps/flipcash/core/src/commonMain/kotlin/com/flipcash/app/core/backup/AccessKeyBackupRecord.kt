package com.flipcash.app.core.backup

/**
 * One account's Access Key backup state as this device stores it. A missing record reads as backed
 * up, so an account made before Group Money is never asked.
 */
enum class AccessKeyBackupRecord(val storedValue: String) {
    /** Not backed up, and the settled balance has not been above zero since creation or migration. */
    Required("required"),

    /** Not backed up, and the settled balance has been above zero at least once: the prompt is owed. */
    RequiredFunded("required_funded"),

    /** Backed up. Never goes back to either other case. */
    BackedUp("backed_up");

    /** Whether the account still owes a backup, funded or not. */
    val needsBackup: Boolean
        get() = this != BackedUp

    companion object {
        fun fromStored(value: String?): AccessKeyBackupRecord? =
            entries.firstOrNull { it.storedValue == value }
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
