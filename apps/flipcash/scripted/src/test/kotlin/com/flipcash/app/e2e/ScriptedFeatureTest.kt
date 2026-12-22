package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.chat.v1.ChatService
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.messaging.v1.MessagingService
import com.codeinc.flipcash.gen.profile.v1.ProfileService
import com.codeinc.opencode.gen.account.v1.OcpAccountService
import com.google.protobuf.ByteString
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import com.codeinc.flipcash.gen.chat.v1.Model as ChatModel
import com.codeinc.flipcash.gen.messaging.v1.Model as MessagingModel

class ScriptedFeatureTest {
    private val dir = Files.createTempDirectory("scripted").toFile()
    private val probe = "test.v1.Probe/Read"
    private val feature = """
        {"schema":2,"id":"probe","base":"scripted-base","seeds":{"default":{}},"rpc":{"$probe":{}}}
    """.trimIndent()

    private fun arming(text: String = feature) = ScriptedArming(
        readAsset = { path ->
            if (path == "e2e/probe.json") text else File("src/main/assets", path).readText()
        },
        logFile = File(dir, "calls.log"),
    )

    private class Probe(private val registerCalls: ScriptedCalls.() -> Unit) : ScriptedFeature {
        override val id = "probe"
        override fun ScriptedCalls.register() = registerCalls()
    }

    @Test
    fun `another feature with no chat and no allowlist registers beside chat`() {
        val other = Probe {
            reply(probe) {
                state.balance += number
                request
            }
        }
        val responder = arming().arm("probe").resolve(setOf(ChatSendRetryFeature(), other))
        fun balance() = OcpAccountService.GetTokenAccountInfosResponse.parseFrom(
            responder.bytes("ocp.account.v1.Account/GetTokenAccountInfos"),
        ).tokenAccountInfosMap.values.single().balance
        assertEquals(25_000_000L, balance())
        assertContentEquals(byteArrayOf(7), responder.bytes(probe, byteArrayOf(7)))
        assertEquals(25_000_001L, balance())
        responder.bytes(probe)
        assertEquals(25_000_003L, balance())
    }

    @Test
    fun `contract errors refuse both modes before an RPC can be logged`() {
        val valid = Probe { reply(probe) { request } }
        val invalid = listOf(
            emptySet(),
            setOf(valid, Probe { reply(probe) { request } }),
            setOf(Probe {}),
            setOf(Probe { reply(probe) { request }; hold("test.v1.Probe/Extra") }),
            setOf(Probe { failOnce(probe) { request } }),
            setOf(Probe { hold(probe) }),
            setOf(Probe { reply(probe) { request }; reply(probe) { request } }),
        )
        for (mode in listOf("", ":record")) {
            val expected = if (mode.isEmpty()) emptyList() else listOf(ScriptedArming.RECORD_MARKER_LINE)
            for (features in invalid) {
                val armed = arming().arm("probe$mode")
                assertFailsWith<ScriptedViolation> { armed.resolve(features) }
                assertEquals(expected, armed.log.lines())
            }
            val chat = arming().arm("chat-send-retry$mode")
            assertFailsWith<ScriptedViolation> { chat.resolve(emptySet()) }
            assertEquals(expected, chat.log.lines())
            val base = arming().arm("scripted-base$mode")
            assertFailsWith<ScriptedViolation> {
                base.resolve(setOf(object : ScriptedFeature {
                    override val id = "scripted-base"
                    override fun ScriptedCalls.register() = Unit
                }))
            }
            assertEquals(expected, base.log.lines())
        }
    }

    private fun assertRejected(text: String, vararg registrations: ScriptedFeature) {
        for (mode in listOf("", ":record")) {
            val armed = arming(text).arm("probe$mode")
            val before = armed.log.lines()
            assertFailsWith<ScriptedViolation> { armed.resolve(registrations.toSet()) }
            assertEquals(before, armed.log.lines())
        }
    }

    @Test
    fun `a feature cannot silently override an inherited method`() {
        assertRejected(feature, Probe {
            reply(probe) { request }
            reply(groupFeed) { request }
        })
    }

    @Test
    fun `a base handler cannot fill in for a missing override`() {
        assertRejected(feature.replace(probe, groupFeed), Probe {})
    }

    @Test
    fun `a declared override cannot replace the open accounts guard`() {
        val submit = "ocp.transaction.v1.Transaction/SubmitIntent"
        assertRejected(feature.replace(probe, submit), Probe { reply(submit) { request } })
    }

    @Test
    fun `unselected features cannot duplicate ids or claim the base id`() {
        val valid = Probe { reply(probe) { request } }
        assertRejected(feature, valid, ChatSendRetryFeature(), ChatSendRetryFeature())
        assertRejected(feature, valid, object : ScriptedFeature {
            override val id = ScriptedScenario.BASE
            override fun ScriptedCalls.register() = Unit
        })
    }

    @Test
    fun `only this feature's Android additions join its shared registrations`() {
        val extra = "test.v1.Probe/Android"
        val text = feature.replaceFirst("{", """{"platforms":{"android":{"rpc":{"$extra":{}}}},""")
        val responder = arming(text).arm("probe").resolve(setOf(Probe {
            reply(probe) { request }
            reply(extra) { request }
        }))
        assertContentEquals(byteArrayOf(1), responder.bytes(extra, byteArrayOf(1)))
    }

    @Test
    fun `a failOnce needs its exact status then ok`() {
        val fail = Probe { failOnce(probe) { request } }
        for (script in listOf(""""internal","ok"""", """"unavailable"""", """"ok","unavailable"""")) {
            val text = feature.replace(""""$probe":{}""", """"$probe":{"script":[$script]}""")
            val armed = arming(text).arm("probe")
            assertFailsWith<ScriptedViolation> { armed.resolve(setOf(fail)) }
            assertTrue(armed.log.lines().isEmpty())
        }
    }

    @Test
    fun `feature and platform overlays preserve inherited optional methods and reject conflicts`() {
        val submit = "ocp.transaction.v1.Transaction/SubmitIntent"
        val flags = "flipcash.account.v1.Account/GetUserFlags"
        val replacement = arming(feature.replace(probe, submit)).arm("probe").scenario
        assertTrue(submit in replacement.optional)
        assertEquals(ScriptedScenario.Entry(), replacement.calls[submit])
        for (bad in listOf(
            feature.replace(probe, flags),
            feature.replace("probe", "wrong"),
            feature.replace("default", "other"),
            feature.replace("scripted-base", "missing"),
            feature.replaceFirst("{", """{"platforms":{"android":{"rpc":{"$probe":{}}}},"""),
            feature.replaceFirst("{", """{"platforms":{"android":{"rpc":{"$flags":{}}}},"""),
            feature.replaceFirst("{", """{"platforms":{"android":{"optional":["$submit"]}},"""),
            feature.replaceFirst("{", """{"platforms":{"ios":{"scripts":{}}},"""),
            feature.replaceFirst("{", """{"hold":["$probe","$probe"],"""),
            feature.replace(probe, "bad name"),
        )) assertFailsWith<ScriptedViolation> { arming(bad).arm("probe") }
    }

    @Test
    fun `plain base has empty feeds and no registration for a chat send`() {
        val responder = arming().arm("scripted-base").resolve(setOf(ChatSendRetryFeature()))
        assertEquals(0, ChatService.GetGroupChatFeedResponse.parseFrom(responder.bytes(groupFeed, inbox)).chatsCount)
        assertEquals(0, ChatService.GetDmChatFeedResponse.parseFrom(responder.bytes(dmFeed)).chatsCount)
        assertIs<ScriptedReply.Violation>(responder.respond(send, byteArrayOf()))
    }

    private val chatId = Common.ChatId.newBuilder().setValue(ByteString.copyFrom(ByteArray(16) { 12 })).build()
    private val send = "flipcash.messaging.v1.Messaging/SendMessage"
    private val groupFeed = "flipcash.chat.v1.Chat/GetGroupChatFeed"
    private val dmFeed = "flipcash.chat.v1.Chat/GetDmChatFeed"
    private val inbox = ChatService.GetGroupChatFeedRequest.newBuilder().setFolder(ChatModel.ChatFolder.INBOX).build().toByteArray()

    private fun ScriptedResponder.bytes(method: String, request: ByteArray = byteArrayOf()) =
        assertIs<ScriptedReply.Response>(respond(method, request)).bytes

    @Test
    fun `GetProfile uses the peer seeded by chat`() {
        val responder = arming().arm("chat-send-retry").resolve(setOf(ChatSendRetryFeature()))
        val peer = userId(ByteArray(16) { 14 })
        val request = ProfileService.GetProfileRequest.newBuilder().setUserId(peer).build()
        val profile = ProfileService.GetProfileResponse.parseFrom(
            responder.bytes("flipcash.profile.v1.Profile/GetProfile", request.toByteArray()),
        ).userProfile
        assertEquals(peer, profile.userId)
        assertEquals("Scripted Peer", profile.displayName)
    }

    @Test
    fun `only the successful retry changes the history, head and last message across repeated polls`() {
        val responder = arming().arm("chat-send-retry").resolve(setOf(ChatSendRetryFeature()))
        val request = MessagingService.SendMessageRequest.newBuilder()
            .setChatId(chatId)
            .setClientMessageId(MessagingModel.ClientMessageId.newBuilder().setValue(ByteString.copyFromUtf8("test")))
        assertIs<ScriptedReply.Violation>(responder.respond(send, request.build().toByteArray()))
        val payload = request.addContent(
            MessagingModel.Content.newBuilder().setText(MessagingModel.TextContent.newBuilder().setText("Hi")),
        ).build().toByteArray()

        fun poll(size: Int): MessagingModel.Message {
            val messages = MessagingService.GetMessagesResponse.parseFrom(
                responder.bytes("flipcash.messaging.v1.Messaging/GetMessages",
                    MessagingService.GetMessagesRequest.newBuilder().setChatId(chatId).build().toByteArray()),
            ).messages.messagesList
            assertEquals(size, messages.size)
            val last = messages.first()
            assertEquals(size.toLong(), last.eventSequence)
            val metadata = ChatService.GetChatResponse.parseFrom(
                responder.bytes("flipcash.chat.v1.Chat/GetChat",
                    ChatService.GetChatRequest.newBuilder().setChatId(chatId).build().toByteArray()),
            ).metadata
            assertEquals(last, metadata.lastMessage)
            assertEquals(last.eventSequence, metadata.latestEventSequence)
            assertEquals(metadata, ChatService.GetGroupChatFeedResponse.parseFrom(responder.bytes(groupFeed, inbox)).chatsList.single())
            assertEquals(0, ChatService.GetDmChatFeedResponse.parseFrom(responder.bytes(dmFeed)).chatsCount)
            fun delta(after: Long) = MessagingService.GetDeltaResponse.parseFrom(
                responder.bytes("flipcash.messaging.v1.Messaging/GetDelta",
                    MessagingService.GetDeltaRequest.newBuilder().setChatId(chatId).setAfterSequence(after).build().toByteArray()),
            )
            assertEquals(messages.reversed(), delta(0).messages.messagesList)
            assertEquals(last.eventSequence, delta(0).latestSequence)
            assertFalse(delta(last.eventSequence).hasMessages())
            return last
        }

        val original = poll(1)
        assertIs<ScriptedReply.Failure>(responder.respond(send, payload))
        assertEquals(original, poll(1))
        responder.allowRetry()
        val sent = MessagingService.SendMessageResponse.parseFrom(responder.bytes(send, payload)).message
        assertEquals(request.clientMessageId, sent.clientMessageId)
        assertEquals(request.contentList, sent.contentList)
        repeat(2) { assertEquals(sent, poll(2)) }
    }

    private val request = File(dir, MANUAL_REQUEST)

    @Test
    fun `manual requests delete malformed and strict specs before arming`() {
        for (bad in listOf("", "probe", "probe:strict", "probe:record\n", "../probe:record", "Probe:record", "probe:record:x", "missing:record")) {
            request.writeText(bad)
            assertFailsWith<ScriptedViolation> { prepareSession(dir, false) { arming().arm(it) } }
            assertFalse(request.exists())
            assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
        }
    }

    @Test
    fun `a linked request is refused and unlinked without touching its target`() {
        val other = File(dir, "other").apply { writeText("probe:record") }
        Files.createSymbolicLink(request.toPath(), other.toPath())
        assertFailsWith<ScriptedViolation> { prepareSession(dir, false) { error("armed") } }
        assertFalse(Files.isSymbolicLink(request.toPath()))
        assertEquals("probe:record", other.readText())
    }

    @Test
    fun `a valid request never authorizes a wipe over unmarked data`() {
        val data = File(dir, "files/data").apply { parentFile!!.mkdirs(); writeText("existing") }
        request.writeText("probe:record")
        assertFailsWith<ScriptedViolation> { prepareSession(dir, false) { arming().arm(it) } }
        assertEquals("existing", data.readText())
        assertFalse(request.exists())
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
    }

    @Test
    fun `manual session is marked once and cleared on the next plain launch`() {
        val state = arming()
        request.writeText("scripted-base:record")
        assertEquals(ScriptedSessionGuard.Outcome.Started, prepareSession(dir, false) {
            assertFalse(request.exists())
            state.arm(it)
        })
        assertTrue(state.armed!!.isRecording)
        val file = File(dir, "files/data").apply { parentFile!!.mkdirs(); writeText("scripted") }
        assertEquals(ScriptedSessionGuard.Outcome.Cleared, prepareSession(dir, false) { error("rearmed") })
        assertFalse(file.exists())
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
    }

    @Test
    fun `runner takes precedence and deletes a stale request without changing mode or log`() {
        val state = arming()
        val strict = state.arm("chat-send-retry")
        request.writeText("scripted-base:record")
        prepareSession(dir, true) { state.rearm(it) }
        assertFalse(request.exists())
        assertTrue(state.armed === strict)
        assertFalse(strict.isRecording)
        assertTrue(strict.log.lines().isEmpty())
    }
}
