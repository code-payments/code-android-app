package com.flipcash.app.analytics

import com.flipcash.analytics.Amount
import com.flipcash.analytics.GroupInviteSource as AnalyticsGroupInviteSource
import com.flipcash.app.core.GroupInviteSource
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.core.navigation.DeeplinkType
import com.flipcash.services.models.AdmitLobbyMemberError
import com.flipcash.services.models.BanUserError
import com.flipcash.services.models.CreateInviteError
import com.flipcash.services.models.DenyLobbyMemberError
import com.flipcash.services.models.EnterLobbyError
import com.flipcash.services.models.JoinChatError
import com.flipcash.services.models.RevokeInviteError
import com.flipcash.services.models.SilenceUserError
import com.flipcash.services.models.MuteChatError
import com.flipcash.services.models.StartChatError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.ChatRules
import com.flipcash.services.user.analyticsDistinctId
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import io.mockk.mockk
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConversionsTest {

    private val mint = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")

    @Test
    fun `a Fiat keeps quarks of ten million or more as a whole number`() {
        val fiat = Fiat(quarks = 25_000_000L, currencyCode = CurrencyCode.USD)

        val amount = fiat.analytics

        assertEquals(
            Amount(fiat = fiat.decimalValue, currency = "USD", usdc = fiat.decimalValue, quarks = 25_000_000L),
            amount,
        )
    }

    @Test
    fun `a LocalFiat carries the native amount, the token amount, the rate and the mint`() {
        val token = Fiat(quarks = 25_000_000L, currencyCode = CurrencyCode.USD)
        val native = Fiat(quarks = 34_000_000L, currencyCode = CurrencyCode.CAD)
        val localFiat = LocalFiat(
            underlyingTokenAmount = token,
            nativeAmount = native,
            rate = Rate(fx = 1.36, currency = CurrencyCode.CAD),
            mint = mint,
        )

        val amount = localFiat.analytics

        assertEquals(
            Amount(
                fiat = native.decimalValue,
                currency = "CAD",
                usdc = token.decimalValue,
                quarks = 25_000_000L,
                exchangeRate = 1.36,
                mint = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v",
            ),
            amount,
        )
    }

    @Test
    fun `every deeplink type maps to its source name`() {
        val id: ID = ByteArray(16).toList()
        val chatId = ChatId(ByteArray(16))
        val types = listOf(
            DeeplinkType.Login(entropy = "e"),
            DeeplinkType.CashLink(entropy = "e"),
            DeeplinkType.TokenInfo(mint = mint),
            DeeplinkType.TipChat(chatId),
            DeeplinkType.GroupChatInvite(chatId = chatId),
            DeeplinkType.Tipcard(userId = id),
            DeeplinkType.Profile(ProfileAddress.ByUsername("someone")),
            DeeplinkType.EmailVerification(email = "a@b.c", code = "123"),
        )

        assertEquals(
            listOf(
                "Login", "CashLink", "TokenInfo", "TipChat",
                "GroupChatInvite", "Tipcard", "Profile", "EmailVerification",
            ),
            types.map { it.analytics },
        )
    }

    @Test
    fun `withoutQueryOrFragment drops the query and the fragment`() {
        assertEquals(
            "https://app.flipcash.com/c/abc",
            "https://app.flipcash.com/c/abc?a=b#c".withoutQueryOrFragment(),
        )
    }

    @Test
    fun `a chat error reports the proto result name, not its message`() {
        assertEquals("RulesNotSatisfied", JoinChatError.RulesNotSatisfied().chatResult)
        assertEquals("NotFound", JoinChatError.NotFound().chatResult)
        assertEquals("Banned", JoinChatError.Banned().chatResult)
        // MuteChatError.Denied's message is "Caller is not a member".
        assertEquals("Denied", MuteChatError.Denied().chatResult)
        assertEquals("TitleModerated", StartChatError.TitleModerated(mockk(relaxed = true)).chatResult)
    }

    @Test
    fun `an invite, lobby or moderation error reports the proto result name`() {
        assertEquals("TooManyInvites", CreateInviteError.TooManyInvites().chatResult)
        assertEquals("Denied", CreateInviteError.Denied().chatResult)
        assertEquals("NotFound", RevokeInviteError.NotFound().chatResult)
        assertEquals("NotInLobby", AdmitLobbyMemberError.NotInLobby().chatResult)
        assertEquals("Denied", DenyLobbyMemberError.Denied().chatResult)
        assertEquals("CannotRestrictCreator", SilenceUserError.CannotRestrictCreator().chatResult)
        assertEquals("CannotRestrictCreator", BanUserError.CannotRestrictCreator().chatResult)
        assertEquals("Unrecognized", BanUserError.Unrecognized().chatResult)
    }

    @Test
    fun `every EnterLobbyError maps to its proto result name or Network`() {
        assertEquals("Denied", EnterLobbyError.Denied().chatResult)
        assertEquals("NotFound", EnterLobbyError.NotFound().chatResult)
        assertEquals("AlreadyMember", EnterLobbyError.AlreadyMember().chatResult)
        assertEquals("LobbyFull", EnterLobbyError.LobbyFull().chatResult)
        assertEquals("TooManyLobbies", EnterLobbyError.TooManyLobbies().chatResult)
        assertEquals("Banned", EnterLobbyError.Banned().chatResult)
        assertEquals("Unrecognized", EnterLobbyError.Unrecognized().chatResult)
        assertEquals("Network", EnterLobbyError.Other(RuntimeException("io")).chatResult)
    }

    @Test
    fun `analyticsId encodes ChatId, ID and PublicKey as lowercase hex matching analyticsDistinctId`() {
        val bytes = byteArrayOf(0x00, 0x0a, 0x1b, 0xff.toByte())
        val id: ID = bytes.toList()
        val keyBytes = ByteArray(32) { i -> i.toByte() }
        assertEquals("000a1bff", ChatId(bytes).analyticsId)
        assertEquals(id.analyticsDistinctId(), id.analyticsId)
        assertEquals(
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
            PublicKey(keyBytes.toList()).analyticsId,
        )
        // Mint.analytics stays base58 and is unaffected by PublicKey.analyticsId.
        assertEquals(mint.base58(), mint.analytics)
    }

    @Test
    fun `every GroupInviteSource maps to its analytics enum`() {
        assertEquals(
            listOf(
                AnalyticsGroupInviteSource.LINK,
                AnalyticsGroupInviteSource.QR,
                AnalyticsGroupInviteSource.CHAT_CARD,
            ),
            listOf(
                GroupInviteSource.Link,
                GroupInviteSource.Qr,
                GroupInviteSource.ChatCard,
            ).map { it.analytics },
        )
    }

    @Test
    fun `a transport failure reports Network`() {
        val cause = RuntimeException("UNAVAILABLE: io exception")
        assertEquals("Network", JoinChatError.Other(cause).chatResult)
    }

    @Test
    fun `a gate mint is the one mint the listener rule names`() {
        val rules = ChatRules(
            listener = listOf(ChatRuleRequirement.MinimumBalance(Fiat(10.0), listOf(mint))),
            speaker = emptyList(),
        )
        assertEquals(mint.base58(), rules.gateMint)
    }

    @Test
    fun `an any-currency or ungated group has no gate mint`() {
        val anyCurrency = ChatRules(
            listener = listOf(ChatRuleRequirement.MinimumBalance(Fiat(10.0), emptyList())),
            speaker = emptyList(),
        )
        assertNull(anyCurrency.gateMint)
        assertNull((null as ChatRules?).gateMint)
    }
}
