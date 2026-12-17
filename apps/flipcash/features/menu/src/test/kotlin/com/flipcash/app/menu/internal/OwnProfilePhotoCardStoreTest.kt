package com.flipcash.app.menu.internal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class OwnProfilePhotoCardStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val ada = OwnProfilePhotoCardStore.accountKey(listOf(1, 2, 0x0f))
    private val bob = OwnProfilePhotoCardStore.accountKey(listOf(9))

    @Test
    fun `an account key is its id in hex`() {
        assertEquals("01020f", ada)
    }

    @Test
    fun `a dismissal is per account`() {
        val store = OwnProfilePhotoCardStore(context)
        store.dismiss(ada)
        assertTrue(store.isDismissed(ada))
        assertFalse(store.isDismissed(bob))
        assertEquals(setOf(ada), store.dismissedAccounts.value)
    }

    @Test
    fun `a dismissal survives a new store, as after a restart or signing out and back in`() {
        OwnProfilePhotoCardStore(context).dismiss(ada)
        val reopened = OwnProfilePhotoCardStore(context)
        assertTrue(reopened.isDismissed(ada))
        reopened.dismiss(bob)
        assertEquals(setOf(ada, bob), OwnProfilePhotoCardStore(context).dismissedAccounts.value)
    }
}
