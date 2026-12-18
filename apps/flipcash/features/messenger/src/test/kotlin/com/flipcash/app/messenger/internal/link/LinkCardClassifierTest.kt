package com.flipcash.app.messenger.internal.link

import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.GroupInviteSource
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.core.navigation.DeeplinkType
import com.flipcash.app.router.Router
import com.flipcash.shared.chat.models.LinkCard
import com.flipcash.shared.chat.ui.DetectedUrl
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.shared.chat.ui.detectUrls
import com.flipcash.shared.chat.ui.linkableText
import com.flipcash.services.models.isUsernameShaped
import com.getcode.opencode.model.core.bytes
import com.getcode.solana.keys.Mint
import dev.theolm.rinku.DeepLink
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Card half of `test-vectors/link_detection.json`. Synced copy — a failure is fixed in the
 * canonical fixture and re-synced to both platforms, never edited here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class LinkCardClassifierTest {

    /**
     * The real `AppRouter` needs an auth state and a current user; classification needs neither.
     * This stands in for the parser only, with the same path rules the real one applies to the
     * routes that can become cards — including its internal jump unwrap, so that a classifier
     * that failed to unwrap first would still reach `CashLink` here and the host gate it skipped
     * would go unnoticed.
     */
    private val router = object : Router {
        override fun classify(deepLink: DeepLink): DeeplinkType? {
            val link = deepLink.unwrapJumpForTest() ?: deepLink
            val path = link.pathSegmentsForTest().firstOrNull()
            return when (path) {
                "c", "cash" -> DeeplinkType.CashLink(link.entropyFragmentForTest().orEmpty())
                "token" -> link.pathSegmentsForTest().getOrNull(1)
                    ?.let { DeeplinkType.TokenInfo(Mint(it)) }
                // As `AppRouter` does: a message link is matched first, on its exact shape;
                // otherwise the id segment is checked and anything after it is not.
                // `/chat/invite` is ahead of every other chat route, as in `AppRouter`; whether
                // its fragment parses does not matter to the classifier.
                "chat" -> link.inviteLinkForTest() ?: link.messageLinkForTest() ?: link.pathSegmentsForTest().getOrNull(1)
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                    ?.let { DeeplinkType.GroupChatInvite(ChatId(it.bytes)) }
                "tip" -> link.pathSegmentsForTest().getOrNull(1)
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                    ?.let { DeeplinkType.Tipcard(it.bytes) }
                else -> link.profileLinkForTest()
            }
        }

        override fun dispatch(deepLink: DeepLink) = error("not used in classification tests")
    }

    private fun DeepLink.inviteLinkForTest(): DeeplinkType? {
        val segments = pathSegmentsForTest()
        if (segments.size != 2 || segments[1] != "invite") return null
        return if (data.contains("#s=")) {
            DeeplinkType.GroupInvite(ByteArray(32))
        } else {
            DeeplinkType.InvalidGroupInvite
        }
    }

    private fun DeepLink.messageLinkForTest(): DeeplinkType.ChatMessage? {
        val segments = pathSegmentsForTest()
        if (segments.size != 4 || segments[2] != "m") return null
        val seq = segments[3].toLongOrNull() ?: return null
        val uuid = runCatching { UUID.fromString(segments[1]) }.getOrNull()
        val chatId = uuid?.let { ChatId(it.bytes) }
            ?: runCatching { ChatId(java.util.Base64.getUrlDecoder().decode(segments[1]).toList()) }.getOrNull()
            ?: return null
        return DeeplinkType.ChatMessage(chatId, seq, isGroup = uuid != null)
    }

    private fun fixture(): JSONObject = JSONObject(
        javaClass.classLoader!!
            .getResourceAsStream("link_detection.json")!!
            .bufferedReader().use { it.readText() }
    )

    private fun vectors(): List<JSONObject> {
        val array = fixture().getJSONArray("vectors")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    @Test
    fun `card eligibility matches the cross-platform vectors`() {
        val classifier = LinkCardClassifier(router)

        for (vector in vectors()) {
            val name = vector.getString("name")
            val spansArray = vector.getJSONArray("spans")
            val links = (0 until spansArray.length()).map {
                val span = spansArray.getJSONObject(it)
                DetectedUrl(
                    start = span.getInt("start"),
                    end = span.getInt("end"),
                    url = span.getString("url"),
                )
            }

            val actual = classifier.firstCard(links)

            val expectedCard = vector.optJSONObject("card")
            if (expectedCard == null) {
                assertEquals(null, actual, "vector `$name`: ${vector.getString("note")}")
            } else {
                val note = vector.getString("note")
                when (val kind = expectedCard.getString("kind")) {
                    "cash" -> {
                        val card = actual as? LinkCard.Cash
                        assertEquals(expectedCard.getString("url"), card?.url, "vector `$name`: $note")
                        assertEquals(
                            LinkCard.Cash.State.Loading,
                            card?.state,
                            "vector `$name` must start with its lookup still to do",
                        )
                    }

                    "token" -> {
                        val card = actual as? LinkCard.TokenInfo
                        assertEquals(expectedCard.getString("url"), card?.url, "vector `$name`: $note")
                        assertEquals(
                            expectedCard.getString("mint"),
                            card?.mint?.description,
                            "vector `$name` must carry the mint from the path",
                        )
                        assertEquals(
                            LinkCard.TokenInfo.State.Loading,
                            card?.state,
                            "vector `$name` must start with its lookup still to do",
                        )
                    }

                    "group" -> {
                        val card = actual as? LinkCard.GroupInvite
                        assertEquals(expectedCard.getString("url"), card?.url, "vector `$name`: $note")
                        assertEquals(
                            LinkCard.GroupInvite.State.Loading,
                            card?.state,
                            "vector `$name` must start with its lookup still to do",
                        )
                    }

                    "user" -> {
                        val card = actual as? LinkCard.User
                        assertEquals(expectedCard.getString("url"), card?.url, "vector `$name`: $note")
                        assertEquals(
                            LinkCard.User.State.Loading,
                            card?.state,
                            "vector `$name` must start with its lookup still to do",
                        )
                    }

                    // LinkCard.Web does not exist yet; compare the url only.
                    "web" -> assertEquals(expectedCard.getString("url"), actual?.url, "vector `$name`: $note")

                    else -> error("vector `$name` has an unknown card kind `$kind`")
                }
                // The card carries one of the spans the transcript would have underlined, which is
                // what lets the bubble draw it in place of exactly that text. Its own url can
                // differ from the span's -- a jump wrapper is unwrapped -- so the span is the link.
                assertTrue(
                    links.any { it.start == actual?.start && it.end == actual.end },
                    "vector `$name` must carry the span its link was detected at",
                )
            }
        }
    }

    @Test
    fun `the host allowlist matches the cross-platform fixture`() {
        val hosts = fixture().getJSONArray("cardHosts")
        val expected = (0 until hosts.length()).map { hosts.getString(it) }.toSet()

        assertEquals(expected, LinkCardClassifier.CARD_HOSTS)
    }

    /**
     * Not yet a fixture vector — raise it against the canonical fixture so iOS is held to it too.
     *
     * The redirector host is card-eligible, but what it redirects *to* is attacker-chosen. The
     * host gate has to land on the unwrapped target, because `AppRouter` unwraps internally and
     * classifies by path alone: gate the wrapper instead and `evil.com/c/#/e=…` comes back as a
     * cash link wearing Flipcash branding.
     */
    @Test
    fun `a jump wrapper pointing off-host is not a card`() {
        val classifier = LinkCardClassifier(router)

        val hostile = "https://jump.flipcash.com/#source=" +
            "https%3A%2F%2Fevil.com%2Fc%2F%23%2Fe%3DKNi8pQr1n5hRU65vKJGge3"

        assertNull(classifier.firstCard(listOf(DetectedUrl(0, hostile.length, hostile))))
    }

    private fun caption(text: String) =
        MessageContent.Media(items = emptyList(), caption = MessageContent.Text(text))

    /** A caption is read exactly as a text message's body: same links, same card. */
    @Test
    fun `a caption with a url yields the same links and card as a text message`() {
        val classifier = LinkCardClassifier(router)
        val body = "look https://example.com/a here"
        val text = MessageContent.Text(body)
        val photo = caption(body)

        val textLinks = detectUrls(text.linkableText().orEmpty())
        val photoLinks = detectUrls(photo.linkableText().orEmpty())
        assertEquals(textLinks, photoLinks)
        assertEquals(1, photoLinks.size)
        assertEquals(
            classifier.firstCard(textLinks),
            classifier.firstCard(photoLinks),
        )
        assertIs<LinkCard.Web>(classifier.firstCard(photoLinks))
    }

    @Test
    fun `a flipcash card in a caption is classified as it is in a text message`() {
        val classifier = LinkCardClassifier(router)
        val url = "https://send.flipcash.com/c/#/e=KNi8pQr1n5hRU65vKJGge3"
        val photoLinks = detectUrls(caption(url).linkableText().orEmpty())
        val textLinks = detectUrls(MessageContent.Text(url).linkableText().orEmpty())

        assertIs<LinkCard.Cash>(classifier.firstCard(photoLinks))
        assertEquals(classifier.firstCard(textLinks), classifier.firstCard(photoLinks))
    }

    @Test
    fun `a cash link before a web link gives the caption the card the text path chooses`() {
        val classifier = LinkCardClassifier(router)
        val body = "send https://send.flipcash.com/c/#/e=KNi8pQr1n5hRU65vKJGge3 and read https://example.com/a"
        val photoCard = classifier.firstCard(detectUrls(caption(body).linkableText().orEmpty()))
        val textCard = classifier.firstCard(detectUrls(MessageContent.Text(body).linkableText().orEmpty()))

        assertIs<LinkCard.Cash>(photoCard)
        assertEquals(textCard, photoCard)
    }

    @Test
    fun `a message that is only a cash link reads as that link`() {
        val classifier = LinkCardClassifier(router)
        val url = "https://send.flipcash.com/c/#/e=KNi8pQr1n5hRU65vKJGge3"

        assertEquals("KNi8pQr1n5hRU65vKJGge3", classifier.wholeCashLink("  $url\n"))
        assertNull(classifier.wholeCashLink("for lunch $url"))
        assertNull(classifier.wholeCashLink("https://send.flipcash.com.evil.com/c/#/e=KNi8pQr1n5hRU65vKJGge3"))
        assertNull(classifier.wholeCashLink("https://app.flipcash.com/token/So11111111111111111111111111111111111111112"))
    }

    /** Not in the canonical fixture yet; iOS holds the same case in its own classifier tests. */
    @Test
    fun `a group invite link becomes a group card`() {
        val classifier = LinkCardClassifier(router)
        val url = "https://app.flipcash.com/chat/6f1c3a9e-2b7d-4e0a-9c55-1d2e3f405162"

        val card = classifier.firstCard(listOf(DetectedUrl(0, url.length, url)))

        val group = card as? LinkCard.GroupInvite
        assertEquals(
            ChatId(UUID.fromString("6f1c3a9e-2b7d-4e0a-9c55-1d2e3f405162").bytes),
            group?.chatId,
        )
        assertEquals(url, group?.url)
        assertEquals(0, group?.start)
        assertEquals(url.length, group?.end)
        assertEquals(LinkCard.GroupInvite.State.Loading, group?.state)
    }

    /**
     * Spec surface 6 and Decision 6: an invite URL gets the card drawn from GetInvite and never a
     * web card, since its fragment is the group's key. `link_detection.json` has no `/chat/invite`
     * case; its `group-invite` vector is the plain join link, which still gets a group card.
     */
    @Test
    fun `an invite link becomes an invite card, and one with no secret gets none`() {
        val classifier = LinkCardClassifier(router)
        val invite = "https://app.flipcash.com/chat/invite#s=${"A".repeat(43)}"
        for (url in listOf(
            invite,
            "https://jump.flipcash.com/#source=" + java.net.URLEncoder.encode(invite, "UTF-8"),
        )) {
            val card = assertIs<LinkCard.InviteLink>(classifier.firstCard(listOf(DetectedUrl(0, url.length, url))), url)
            assertEquals(invite, card.url, url)
            assertEquals(LinkCard.InviteLink.State.Loading, card.state, url)
        }
        for (url in listOf("https://app.flipcash.com/chat/invite")) {
            assertNull(classifier.firstCard(listOf(DetectedUrl(0, url.length, url))), url)
        }
    }

    @Test
    fun `an invite card's toString leaves the secret out`() {
        val url = "https://app.flipcash.com/chat/invite#s=${"A".repeat(43)}"
        val card = LinkCard.InviteLink(url = url, start = 0, end = url.length, state = LinkCard.InviteLink.State.Loading)
        assertFalse("A".repeat(43) in card.toString())
    }

    @Test
    fun `an invite link beside an outside link is the card, not a web preview of either`() {
        val classifier = LinkCardClassifier(router)
        val invite = "https://app.flipcash.com/chat/invite#s=${"A".repeat(43)}"
        val outside = "https://example.com/post"

        val card = classifier.firstCard(
            listOf(
                DetectedUrl(0, invite.length, invite),
                DetectedUrl(invite.length + 1, invite.length + 1 + outside.length, outside),
            )
        )

        assertEquals(invite, assertIs<LinkCard.InviteLink>(card).url)
    }

    /**
     * The fake router above stands in for the parser. These run the real `AppRouter` (through the
     * module that builds it), so a route the fake mis-states cannot hide an invite card.
     */
    @Test
    fun `the real router gives an invite link its invite card on every host and wrapper`() {
        val classifier = LinkCardClassifier(
            com.flipcash.app.router.inject.RouterModule.providesRouter(io.mockk.mockk(relaxed = true)),
        )
        val secret = "A".repeat(43)
        val invite = "/chat/invite#s=$secret"
        for (url in listOf(
            "https://app.flipcash.com$invite",
            "https://flipcash.com$invite",
            "https://jump.flipcash.com/#source=" +
                java.net.URLEncoder.encode("https://app.flipcash.com$invite", "UTF-8"),
        )) {
            assertIs<LinkCard.InviteLink>(classifier.firstCard(listOf(DetectedUrl(0, url.length, url))), url)
            assertEquals(32, classifier.inviteSecret(url)?.size, url)
        }
        // No secret: no card, and the website rule does not unfurl it either.
        for (url in listOf(
            "https://app.flipcash.com/chat/invite",
            "https://app.flipcash.com/chat/invite#s=",
            "https://flipcash.com/chat/invite",
        )) {
            assertNull(classifier.firstCard(listOf(DetectedUrl(0, url.length, url))), url)
            assertNull(classifier.inviteSecret(url), url)
        }
        assertNull(classifier.inviteSecret("https://example.com$invite"))
    }

    /**
     * A tapped invite link opens its landing in the app, never the browser, so the secret in the
     * fragment stays on the device. Runs the real router, as the card test above does.
     */
    @Test
    fun `a tapped invite link opens the invite landing in the app`() {
        val classifier = LinkCardClassifier(
            com.flipcash.app.router.inject.RouterModule.providesRouter(io.mockk.mockk(relaxed = true)),
        )
        val invite = "/chat/invite#s=${"A".repeat(43)}"
        for (url in listOf(
            "https://app.flipcash.com$invite",
            "https://flipcash.com$invite",
            "https://jump.flipcash.com/#source=" +
                java.net.URLEncoder.encode("https://app.flipcash.com$invite", "UTF-8"),
        )) {
            val route = assertIs<AppRoute.Messaging.GroupInvite>(classifier.inviteRoute(url), url)
            assertEquals(32, route.secret?.size, url)
            assertEquals(GroupInviteSource.ChatCard, route.source, url)
        }

        assertEquals(
            AppRoute.Messaging.GroupInvite(null, GroupInviteSource.ChatCard),
            classifier.inviteRoute("https://app.flipcash.com/chat/invite"),
        )
        assertNull(classifier.inviteRoute("https://example.com$invite"))
        assertNull(classifier.inviteRoute("https://app.flipcash.com/chat/${UUID.randomUUID()}"))
    }

    /** The send-cash path under a chat opens a payment, not the group, so it stays a plain link. */
    @Test
    fun `a chat send cash link stays a link`() {
        val classifier = LinkCardClassifier(router)
        val url = "https://app.flipcash.com/chat/6f1c3a9e-2b7d-4e0a-9c55-1d2e3f405162/send"

        assertNull(classifier.firstCard(listOf(DetectedUrl(0, url.length, url))))
    }

    @Test
    fun `a group message link becomes a message card, not an invite`() {
        val url = "https://app.flipcash.com/chat/6f1c3a9e-2b7d-4e0a-9c55-1d2e3f405162/m/42"

        val card = cardFor(url)

        val message = assertIs<LinkCard.Message>(card)
        assertEquals(ChatId(UUID.fromString("6f1c3a9e-2b7d-4e0a-9c55-1d2e3f405162").bytes), message.chatId)
        assertEquals(42L, message.messageId)
        assertTrue(message.isGroup)
        assertEquals(url, message.url)
        assertEquals(LinkCard.Message.State.Loading, message.state)
    }

    @Test
    fun `a DM message link becomes a message card`() {
        val dmId = List(32) { it.toByte() }
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(dmId.toByteArray())
        val url = "https://app.flipcash.com/chat/$encoded/m/7"

        val message = assertIs<LinkCard.Message>(cardFor(url))

        assertEquals(ChatId(dmId), message.chatId)
        assertEquals(7L, message.messageId)
        assertFalse(message.isGroup)
    }

    /** The invite card wants the bare `/chat/{uuid}`, so a message link cut short gets no card. */
    @Test
    fun `a message link with no number gets no card`() {
        val url = "https://app.flipcash.com/chat/6f1c3a9e-2b7d-4e0a-9c55-1d2e3f405162/m"

        assertNull(cardFor(url))
    }

    @Test
    fun `a message link off the app host is a web page`() {
        val url = "https://example.com/chat/6f1c3a9e-2b7d-4e0a-9c55-1d2e3f405162/m/42"

        assertIs<LinkCard.Web>(cardFor(url))
    }

    // Person cards

    private fun cardFor(url: String): LinkCard? =
        LinkCardClassifier(router).firstCard(listOf(DetectedUrl(0, url.length, url)))

    private val userId = UUID.fromString("2b0b4d1e-9f3e-4c21-9f1a-6d5f7c8e9a0b").bytes

    @Test
    fun `a handle link becomes a person card`() {
        val user = cardFor("https://flipcash.com/satoshi") as? LinkCard.User

        assertEquals(LinkCard.User.Identity.ByUsername("satoshi"), user?.identity)
        assertEquals("@satoshi", user?.linkedHandle)
        assertEquals(LinkCard.User.State.Loading, user?.state)
    }

    @Test
    fun `an id link becomes a person card`() {
        listOf(
            "https://flipcash.com/2b0b4d1e-9f3e-4c21-9f1a-6d5f7c8e9a0b",
            "https://flipcash.com/tip/2b0b4d1e-9f3e-4c21-9f1a-6d5f7c8e9a0b",
        ).forEach { url ->
            val user = cardFor(url) as? LinkCard.User
            assertEquals(LinkCard.User.Identity.ById(userId), user?.identity, url)
            assertNull(user?.linkedHandle, url)
        }
    }

    /**
     * The router reads any single segment as a handle, so only the host gate stops these from
     * becoming person cards; they fall through to the outside-link card.
     */
    @Test
    fun `a person shaped link on another host stays a link`() {
        listOf(
            "https://discord.gg/x",
            "https://t.me/satoshi",
            "https://example.com/2b0b4d1e-9f3e-4c21-9f1a-6d5f7c8e9a0b",
            "https://example.com/tip/2b0b4d1e-9f3e-4c21-9f1a-6d5f7c8e9a0b",
        ).forEach { assertTrue(cardFor(it) is LinkCard.Web, it) }
    }

    /** HttpUrl would decode the escape and fetch `example.com`; iOS refuses it (parity decision D11). */
    @Test
    fun `a percent escaped host gets no web card`() {
        assertNull(cardFor("https://ex%61mple.com/"))
    }

    /** iOS gives an explicit port other than 443 no card (parity decision D12). */
    @Test
    fun `a port other than 443 gets no web card`() {
        assertNull(cardFor("https://example.com:6379/"))
        assertNull(cardFor("https://example.com:8443/a"))
        assertTrue(cardFor("https://example.com:443/") is LinkCard.Web)
        assertTrue(cardFor("https://example.com/") is LinkCard.Web)
    }

    /** `HttpUrl` keeps the trailing dot, so the host rule has to refuse it (parity decision D13). */
    @Test
    fun `a trailing dot host gets no web card`() {
        assertNull(cardFor("https://localhost./"))
        assertNull(cardFor("https://a.local./"))
        assertNull(cardFor("https://example.com./"))
    }

    /** P25: the website's own pages are web cards, never a person card. */
    @Test
    fun `a website page is a web card`() {
        listOf(
            "https://flipcash.com/download",
            "https://flipcash.com/Privacy",
            "https://flipcash.com/terms",
            "https://flipcash.com/currencycreator",
            "https://flipcash.com/api",
            "https://www.flipcash.com/about",
        ).forEach { assertIs<LinkCard.Web>(cardFor(it), it) }
    }

    /** P25: a seed, entropy or verification code is never fetched as a website page. */
    @Test
    fun `a website link carrying a secret is not a card`() {
        listOf(
            "https://flipcash.com/login/e=KNi8pQr1n5hRU65vKJGge3",
            "https://flipcash.com/LOGIN/e=KNi8pQr1n5hRU65vKJGge3",
            "https://flipcash.com/login",
            "https://www.flipcash.com/verify?email=a%40b.com&code=123456",
            "https://flipcash.com/c/other",
            "https://flipcash.com/cash/other",
            "https://flipcash.com/#/e=KNi8pQr1n5hRU65vKJGge3",
            "https://flipcash.com/download#",
        ).forEach { assertNull(cardFor(it), it) }
    }

    /** P25 is the website only: the app hosts' unknown paths stay links. */
    @Test
    fun `an app host path that does not classify is not a card`() {
        listOf(
            "https://app.flipcash.com/download",
            "https://send.flipcash.com/",
            "https://jump.flipcash.com/",
        ).forEach { assertNull(cardFor(it), it) }
    }

    /** A jump wrapper is unwrapped once. One pointing at another jump is malformed, not a card. */
    @Test
    fun `a jump wrapper pointing at another jump is not a card`() {
        val classifier = LinkCardClassifier(router)

        val nested = "https://jump.flipcash.com/#source=" +
            "https%3A%2F%2Fjump.flipcash.com%2F%23source%3Dhttps%253A%252F%252Fsend.flipcash.com%252Fc%252F%2523%252Fe%253DKNi8pQr1n5hRU65vKJGge3"

        assertNull(classifier.firstCard(listOf(DetectedUrl(0, nested.length, nested))))
    }
}

/**
 * `AppRouter`'s bare-host person link. Its reserved list is `internal` to the router module, so a
 * copy stands in here; `AppRouterTest` holds the real list to the website's pages.
 */
private fun DeepLink.profileLinkForTest(): DeeplinkType? {
    val uri = uriForTest()
    if (uri.host?.removePrefix("www.") != "flipcash.com") return null
    val segment = uri.pathSegments.singleOrNull()?.lowercase() ?: return null
    if (Regex("^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$").matches(segment)) {
        return DeeplinkType.Profile(ProfileAddress.ById(UUID.fromString(segment).bytes))
    }
    return if (segment.isUsernameShaped() && segment !in reservedProfilePathsForTest) {
        DeeplinkType.Profile(ProfileAddress.ByUsername(segment))
    } else {
        null
    }
}

private val reservedProfilePathsForTest = setOf(
    "download", "privacy", "terms", "support", "help", "about", "blog", "legal", "currencycreator",
    "app", "api", "assets", "fonts", "icons", "js", "v1", "pool", "wallet",
    "login", "c", "cash", "verify", "token", "chat", "tip",
)

private fun DeepLink.uriForTest() = android.net.Uri.parse(data)

private fun DeepLink.pathSegmentsForTest(): List<String> =
    uriForTest().pathSegments.orEmpty()

private fun DeepLink.entropyFragmentForTest(): String? =
    uriForTest().encodedFragment
        ?.split("/")
        ?.firstOrNull { it.startsWith("e=") }
        ?.removePrefix("e=")

private fun DeepLink.unwrapJumpForTest(): DeepLink? {
    val uri = uriForTest()
    if (uri.host != "jump.flipcash.com") return null
    val source = uri.encodedFragment?.removePrefix("source=") ?: return null
    return DeepLink(android.net.Uri.decode(source))
}
