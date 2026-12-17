package com.flipcash.app.menu.internal

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which accounts dismissed You's "Add a Profile Photo" card on this device (R8). Kept per account in
 * its own preferences file, which logging out leaves alone, so signing back in to an account keeps
 * its choice; it is not synced. Mirrors iOS `ProfilePhotoCardDismissal`.
 */
@Singleton
internal class OwnProfilePhotoCardStore(private val prefs: SharedPreferences) {

    @Inject
    constructor(@ApplicationContext context: Context) :
        this(context.getSharedPreferences(FileName, Context.MODE_PRIVATE))

    private val dismissed = MutableStateFlow(read())

    /** The account keys whose card was dismissed. */
    val dismissedAccounts: StateFlow<Set<String>> = dismissed.asStateFlow()

    fun isDismissed(accountKey: String): Boolean = accountKey in dismissed.value

    fun dismiss(accountKey: String) {
        val next = dismissed.value + accountKey
        prefs.edit().putStringSet(Key, next).apply()
        dismissed.value = next
    }

    private fun read(): Set<String> = prefs.getStringSet(Key, emptySet()).orEmpty().toSet()

    internal companion object {
        const val FileName = "com.flipcash.profile.photo_card"
        const val Key = "dismissed_accounts"

        /** A stable key for an account id: its bytes in hex, not the list's `toString()`. */
        fun accountKey(id: List<Byte>): String = id.joinToString("") { "%02x".format(it) }
    }
}
