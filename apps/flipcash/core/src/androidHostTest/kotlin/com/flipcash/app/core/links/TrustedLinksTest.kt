package com.flipcash.app.core.links

import android.content.Context
import androidx.compose.ui.platform.UriHandler
import com.flipcash.core.R
import com.getcode.manager.BottomBarManager
import com.getcode.manager.SelectedBottomBarAction
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrustedLinksTest {

    @Before
    fun clearBottomBarBefore() {
        BottomBarManager.clear()
    }

    @After
    fun clearBottomBarAfter() {
        BottomBarManager.clear()
    }

    @Test
    fun `a trusted host opens without a warning`() {
        assertEquals(LinkDestination.Trusted("x.com"), classifyLink("https://x.com/flipcash", setOf("x.com")))
        assertEquals(LinkDestination.Trusted("x.com"), classifyLink("HTTPS://X.com:443/", setOf("x.com")))
    }

    @Test
    fun `trusting a host does not cover its subdomains or lookalikes`() {
        val trusted = setOf("x.com")
        assertEquals(LinkDestination.External("mail.x.com"), classifyLink("https://mail.x.com", trusted))
        assertEquals(LinkDestination.External("x.com.evil.tld"), classifyLink("https://x.com.evil.tld", trusted))
        assertEquals(LinkDestination.External("evilx.com"), classifyLink("https://evilx.com", trusted))
    }

    @Test
    fun `a trusted parent does not cover its own subdomain the other way round`() {
        assertEquals(LinkDestination.External("x.com"), classifyLink("https://x.com", setOf("mail.x.com")))
    }

    @Test
    fun `a homograph is matched on its punycode, not on how it looks`() {
        // Cyrillic "а" in place of the Latin one.
        val homograph = "https://flipcаsh.io/"
        val ascii = (classifyLink(homograph) as LinkDestination.External).host
        assertEquals(LinkDestination.External(ascii), classifyLink(homograph, setOf("flipcash.io")))
        assertEquals(LinkDestination.Trusted(ascii), classifyLink(homograph, setOf(ascii)))
    }

    @Test
    fun `first-party hosts keep their own handling`() {
        assertEquals(LinkDestination.FirstParty, classifyLink("https://flipcash.com", setOf("flipcash.com")))
    }

    @Test
    fun `a link with no host is never offered for trust`() {
        val warning = warning(LinkDestination.External("mailto", trustable = false))
        assertNull(warning.message.checkbox)
    }

    @Test
    fun `open website with the box checked trusts the host and opens`() {
        val warning = warning()
        assertNotNull(warning.message.checkbox).onCheckedChange(true)
        warning.message.actions.single().onClick()

        assertEquals(listOf("x.com"), warning.trusted)
        assertEquals(1, warning.opened)
    }

    @Test
    fun `open website with the box unchecked opens without trusting`() {
        val warning = warning()
        warning.message.actions.single().onClick()

        assertEquals(emptyList(), warning.trusted)
        assertEquals(1, warning.opened)
    }

    @Test
    fun `unticking before open website saves nothing`() {
        val warning = warning()
        val checkbox = assertNotNull(warning.message.checkbox)
        checkbox.onCheckedChange(true)
        checkbox.onCheckedChange(false)
        warning.message.actions.single().onClick()

        assertEquals(emptyList(), warning.trusted)
    }

    @Test
    fun `cancel or dismiss with the box checked saves nothing`() {
        val warning = warning()
        assertNotNull(warning.message.checkbox).onCheckedChange(true)
        warning.message.onClose(SelectedBottomBarAction(-1))

        assertEquals(emptyList(), warning.trusted)
        assertEquals(0, warning.opened)
    }

    @Test
    fun `each warning starts unchecked`() {
        val first = warning()
        assertNotNull(first.message.checkbox).onCheckedChange(true)

        val second = warning()
        second.message.actions.single().onClick()

        assertEquals(emptyList(), second.trusted)
    }

    @Test
    fun `external link confirmation is off by default`() {
        assertFalse(EXTERNAL_LINK_CONFIRMATION_ENABLED)
    }

    @Test
    fun `default handler opens untrusted link directly without warning or reading trusted hosts`() {
        val url = "https://example.com/path"
        val opened = mutableListOf<String>()
        val unreadTrusted = object : TrustedWebsites {
            override val websites: StateFlow<List<TrustedWebsite>>
                get() = error("trusted websites should not be read when confirmation is disabled")

            override fun trust(host: String) = Unit
            override fun remove(host: String) = Unit
        }
        val handler = ExternalLinkUriHandler(
            context = mockk<Context>(),
            delegate = recordingUriHandler(opened),
            trusted = unreadTrusted,
        )

        handler.openUri(url)

        assertEquals(listOf(url), opened)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `confirming handler warns before untrusted link and opens on confirmation`() {
        val url = "https://example.com/path"
        val opened = mutableListOf<String>()
        val context = mockk<Context> {
            every { getString(R.string.prompt_title_externalLink) } returns "You're Leaving Flipcash"
            every { getString(R.string.prompt_description_externalLink, "example.com") } returns
                "This will open example.com. Never share your Access Key with a website"
            every { getString(R.string.action_openWebsite) } returns "Open Website"
            every { getString(R.string.action_dontAskAgainForHost, "example.com") } returns
                "Don't ask again for example.com"
        }
        val handler = ExternalLinkUriHandler(
            context = context,
            delegate = recordingUriHandler(opened),
            trusted = NoTrustedWebsites,
            confirmationEnabled = true,
        )

        handler.openUri(url)

        assertEquals(emptyList(), opened)
        val message = BottomBarManager.messages.value.single()
        assertEquals("You're Leaving Flipcash", message.title)
        assertEquals("This will open example.com. Never share your Access Key with a website", message.subtitle)
        message.actions.single().onClick()
        assertEquals(listOf(url), opened)
    }

    @Test
    fun `confirming handler opens first-party link directly`() {
        val host = FIRST_PARTY_HOSTS.sorted().first()
        val url = "https://$host/somehandle"
        val opened = mutableListOf<String>()
        val handler = ExternalLinkUriHandler(
            context = mockk<Context>(),
            delegate = recordingUriHandler(opened),
            trusted = NoTrustedWebsites,
            confirmationEnabled = true,
        )

        handler.openUri(url)

        assertEquals(listOf(url), opened)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `confirming handler opens trusted host directly without warning`() {
        val url = "https://example.com/path"
        val opened = mutableListOf<String>()
        val trusted = object : TrustedWebsites {
            override val websites: StateFlow<List<TrustedWebsite>> =
                MutableStateFlow(listOf(TrustedWebsite("example.com", 1_000L)))

            override fun trust(host: String) = Unit
            override fun remove(host: String) = Unit
        }
        val handler = ExternalLinkUriHandler(
            context = mockk<Context>(),
            delegate = recordingUriHandler(opened),
            trusted = trusted,
            confirmationEnabled = true,
        )

        handler.openUri(url)

        assertEquals(listOf(url), opened)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    private fun recordingUriHandler(opened: MutableList<String>): UriHandler = object : UriHandler {
        override fun openUri(uri: String) {
            opened += uri
        }
    }

    private class Warning(destination: LinkDestination.External) {
        val trusted = mutableListOf<String>()
        var opened = 0
        val message = externalLinkWarning(
            destination = destination,
            title = "You're Leaving Flipcash",
            message = "This will open ${destination.host}.",
            openWebsite = "Open Website",
            dontAskAgain = "Don't ask again for ${destination.host}",
            onTrust = { trusted += it },
            open = { opened++ },
        )
    }

    private fun warning(destination: LinkDestination.External = LinkDestination.External("x.com")) =
        Warning(destination)
}
