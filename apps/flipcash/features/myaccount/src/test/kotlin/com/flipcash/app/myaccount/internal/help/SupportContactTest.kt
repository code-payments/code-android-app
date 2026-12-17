package com.flipcash.app.myaccount.internal.help

import com.flipcash.features.myaccount.R
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.FakeResourceHelper
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SupportContactTest {

    private val resources = FakeResourceHelper()
    private var copies = 0
    private val contact = SupportContact(resources = resources, onCopy = { copies++ })

    @Before
    fun setUp() = BottomBarManager.clear()

    @After
    fun tearDown() = BottomBarManager.clear()

    // support-mail
    @Test
    fun `the draft is a bare mailto to support with no subject or body`() {
        val opened = mutableListOf<String>()
        contact.start(open = { opened += it; true })
        assertEquals(listOf("mailto:support@flipcash.com"), opened)
    }

    @Test
    fun `an accepted draft shows no fallback`() {
        contact.start(open = { true })
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    // support-fallback
    @Test
    fun `a draft no app takes shows the address with Copy and cancel`() {
        contact.start(open = { false })
        val message = BottomBarManager.messages.value.single()
        assertEquals(resources.getString(R.string.action_contactSupport), message.title)
        assertEquals(resources.getString(R.string.label_supportEmail), message.subtitle)
        assertEquals(listOf(resources.getString(R.string.action_copy)), message.actions.map { it.text.text })
        assertTrue(message.showCancel)
    }

    @Test
    fun `Copy in the fallback copies the address`() {
        contact.start(open = { false })
        BottomBarManager.messages.value.single().actions.single().onClick()
        assertEquals(1, copies)
    }
}
