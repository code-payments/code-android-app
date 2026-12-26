package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.account.v1.FlipcashAccountService
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.messaging.v1.MessagingService
import com.codeinc.opencode.gen.account.v1.OcpAccountService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.google.protobuf.ByteString
import io.grpc.Status
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.codeinc.flipcash.gen.messaging.v1.Model as MessagingModel

class ScriptedScenarioTest {
    private val assetDir = File("src/main/assets/e2e")
    private val baseText = File(assetDir, "scripted-base.json").readText()
    private val scenarioText = File(assetDir, "chat-send-retry.json").readText()
    private val baseAllowText = File(assetDir, "scripted-base.allow.json").readText()
    private val allowText = File(assetDir, "chat-send-retry.allow.json").readText()

    private val userFlags = "flipcash.account.v1.Account/GetUserFlags"
    private val setDisplayName = "flipcash.profile.v1.Profile/SetDisplayName"
    private val send = "flipcash.messaging.v1.Messaging/SendMessage"
    private val submit = "ocp.transaction.v1.Transaction/SubmitIntent"

    private fun responder(record: Boolean = false, allow: String = allowText) =
        arming(allow = allow).arm(if (record) "chat-send-retry:record" else "chat-send-retry")
            .resolve(setOf(ChatSendRetryFeature()))

    private fun decode(text: String) = ScriptedScenario.decode(baseText, "chat-send-retry", text)

    private fun sendRequest(clientId: ByteArray, chat: ByteArray = ByteArray(16) { 0x0c }): ByteArray =
        MessagingService.SendMessageRequest.newBuilder()
            .setChatId(Common.ChatId.newBuilder().setValue(ByteString.copyFrom(chat)))
            .addContent(MessagingModel.Content.newBuilder().setText(MessagingModel.TextContent.newBuilder().setText("Hi")))
            .setClientMessageId(MessagingModel.ClientMessageId.newBuilder().setValue(ByteString.copyFrom(clientId)))
            .build().toByteArray()

    private fun openAccountsRequest(): ByteArray =
        OcpTransactionService.SubmitIntentRequest.newBuilder()
            .setSubmitActions(
                OcpTransactionService.SubmitIntentRequest.SubmitActions.newBuilder()
                    .setMetadata(
                        OcpTransactionService.Metadata.newBuilder()
                            .setOpenAccounts(OcpTransactionService.OpenAccountsMetadata.getDefaultInstance()),
                    ),
            ).build().toByteArray()

    // region Scenario

    @Test
    fun `the bundled scenario decodes`() {
        val scenario = decode(scenarioText)
        assertEquals("chat-send-retry", scenario.id)
        assertEquals(25_000_000L, scenario.balance.usdfQuarks)
        assertEquals(14, scenario.rpc.size)
        assertTrue(scenario.rpc.getValue("flipcash.messaging.v1.Messaging/GetDelta").optional)
        // Android scripts one more method than the shared 14, from its own platform data.
        assertEquals(15, scenario.calls.size)
        assertEquals(ScriptedScenario.Entry(), scenario.calls.getValue(userFlags))
        assertEquals(
            setOf(submit, "flipcash.account.v1.Account/GetUnauthenticatedUserFlags", "flipcash.messaging.v1.Messaging/GetDelta"),
            scenario.optional,
        )
        assertFalse(userFlags in scenario.rpc)
    }

    @Test
    fun `the bundled allowlist is the measured fourteen and never repeats a scripted method`() {
        val methods = listOf(baseAllowText, allowText).flatMap { ScriptedAllowlist.decode(it).unimplemented }
        assertEquals(14, methods.size)
        assertEquals(14, methods.toSet().size)
        assertTrue(methods.intersect(decode(scenarioText).calls.keys).isEmpty())
        assertFalse(userFlags in methods)
        assertFalse("flipcash.profile.v1.Profile/SetDisplayName" in methods)
    }

    @Test
    fun `platform data with an unknown platform, a repeated method or a bad optional is a violation`() {
        val unknown = baseText.replace("\"android\": {", "\"web\": {")
        assertFailsWith<ScriptedViolation> { ScriptedScenario.decode(unknown) }
        val repeats = baseText.replace(userFlags, "flipcash.account.v1.Account/Login")
        assertFailsWith<ScriptedViolation> { ScriptedScenario.decode(repeats) }
        val optionalPlatformMethod = baseText.replace(
            "\"optional\": [",
            "\"optional\": [\"$userFlags\",",
        )
        assertFailsWith<ScriptedViolation> { ScriptedScenario.decode(optionalPlatformMethod) }
    }

    private fun edited(from: Regex, to: String): String {
        val text = scenarioText.replaceFirst(from, to)
        assertTrue(text != scenarioText, "the edit for $from did not apply")
        return text
    }

    private fun reasonFor(text: String): String = assertFailsWith<ScriptedViolation> {
        arming(feature = text).arm("chat-send-retry").resolve(setOf(ChatSendRetryFeature()))
    }.reason

    @Test
    fun `a private chat or a chat with rules is a violation`() {
        val private = edited(Regex("\"isPrivate\"\\s*:\\s*false"), "\"isPrivate\": true")
        val rules = edited(Regex("\"rules\"\\s*:\\s*\\[\\s*]"), "\"rules\": [\"speaker\"]")
        assertEquals("the chat must be non-private with no rules", reasonFor(private))
        assertEquals("the chat must be non-private with no rules", reasonFor(rules))
    }

    @Test
    fun `SubmitIntent requires exactly one ok even in record mode`() {
        val script = Regex(""""script"\s*:\s*\[\s*"ok"\s*]""")
        for (replacement in listOf("", """"script":["ok","ok"]""")) {
            val base = baseText.replaceFirst(script, replacement)
            for (mode in listOf("", ":record")) {
                val armed = arming(base = base).arm("scripted-base$mode")
                assertFailsWith<ScriptedViolation> { armed.resolve(emptySet()) }
            }
        }
    }

    @Test
    fun `a method scripted as hold must be listed in hold, and the reverse`() {
        val unlisted = baseText.replaceFirst(Regex("\"hold\"\\s*:\\s*\\[[^\\]]*]"), "\"hold\": []")
        assertFailsWith<ScriptedViolation> {
            arming(base = unlisted).arm("chat-send-retry").resolve(setOf(ChatSendRetryFeature()))
        }
        val notHeld = baseText.replace("\"hold\": [", "\"hold\": [\"flipcash.account.v1.Account/Login\",")
        assertFailsWith<ScriptedViolation> {
            arming(base = notHeld).arm("chat-send-retry").resolve(setOf(ChatSendRetryFeature()))
        }
    }

    @Test
    fun `an unknown key is a violation`() {
        assertFailsWith<ScriptedViolation> { decode(scenarioText.replaceFirst("{", """{"steps": [], """)) }
        assertFailsWith<ScriptedViolation> {
            ScriptedScenario.decode(baseText.replaceFirst(""""android": {""", """"android": {"scripts": {}, """))
        }
    }

    @Test
    fun `a wrong schema is a violation`() {
        assertFailsWith<ScriptedViolation> { decode(scenarioText.replace("schema\": 2", "schema\": 1")) }
    }

    @Test
    fun `a legacy reply name is a violation`() {
        assertFailsWith<ScriptedViolation> { decode(scenarioText.replaceFirst("{}", """{"reply":"somethingElse"}""")) }
    }

    @Test
    fun `an unknown script status is a violation`() {
        assertTrue("failOnce mismatch" in reasonFor(scenarioText.replace("unavailable", "gone")))
    }

    @Test
    fun `an allowlist for another scenario is a violation`() {
        assertFailsWith<ScriptedViolation> {
            responder(allow = """{"scenario":"other","unimplemented":[]}""")
        }
    }

    @Test
    fun `an allowlist that repeats a scripted method is a violation`() {
        assertFailsWith<ScriptedViolation> {
            responder(allow = """{"scenario":"chat-send-retry","unimplemented":["$send"]}""")
        }
    }

    // endregion

    // region Responder

    @Test
    fun `an unlisted method is a violation`() {
        val reply = responder().respond("flipcash.account.v1.Account/Surprise", ByteArray(0))
        assertIs<ScriptedReply.Violation>(reply)
        assertEquals("violation", reply.outcome)
    }

    @Test
    fun `a record run logs an unlisted method as unscripted`() {
        val reply = responder(record = true).respond("flipcash.account.v1.Account/Surprise", ByteArray(0))
        assertIs<ScriptedReply.Unscripted>(reply)
        assertEquals("unscripted", reply.outcome)
    }

    @Test
    fun `an allowlisted method answers unimplemented`() {
        val method = "flipcash.chat.v1.Chat/GetPinnedMessages"
        val reply = responder(allow = """{"scenario":"chat-send-retry","unimplemented":["$method"]}""")
            .respond(method, ByteArray(0))
        assertIs<ScriptedReply.Unimplemented>(reply)
    }

    @Test
    fun `GetUserFlags answers OK with a registered account`() {
        val reply = responder().respond(userFlags, FlipcashAccountService.GetUserFlagsRequest.getDefaultInstance().toByteArray())
        assertIs<ScriptedReply.Response>(reply)
        assertEquals("ok", reply.outcome)
        val parsed = FlipcashAccountService.GetUserFlagsResponse.parseFrom(reply.bytes)
        assertEquals(FlipcashAccountService.GetUserFlagsResponse.Result.OK, parsed.result)
        assertTrue(parsed.userFlags.isRegisteredAccount)
    }

    @Test
    fun `SetDisplayName is not scripted, so it is a violation and never answered`() {
        assertIs<ScriptedReply.Violation>(responder().respond(setDisplayName, ByteArray(0)))
        assertIs<ScriptedReply.Unscripted>(responder(record = true).respond(setDisplayName, ByteArray(0)))
    }

    @Test
    fun `an allowlist that repeats GetUserFlags is a violation`() {
        assertFailsWith<ScriptedViolation> {
            responder(allow = """{"scenario":"chat-send-retry","unimplemented":["$userFlags"]}""")
        }
    }

    @Test
    fun `the balance is a locked, existing USDF account of 25 dollars`() {
        val owner = com.codeinc.opencode.gen.common.v1.Model.SolanaAccountId.newBuilder()
            .setValue(ByteString.copyFrom(ByteArray(32) { 3 })).build()
        val request = OcpAccountService.GetTokenAccountInfosRequest.newBuilder().setOwner(owner).build().toByteArray()
        val reply = responder().respond("ocp.account.v1.Account/GetTokenAccountInfos", request)
        assertIs<ScriptedReply.Response>(reply)
        val info = OcpAccountService.GetTokenAccountInfosResponse.parseFrom(reply.bytes).tokenAccountInfosMap.values.single()
        assertEquals(OcpAccountService.TokenAccountInfo.BalanceSource.BALANCE_SOURCE_BLOCKCHAIN, info.balanceSource)
        assertEquals(OcpAccountService.TokenAccountInfo.ManagementState.MANAGEMENT_STATE_LOCKED, info.managementState)
        assertEquals(OcpAccountService.TokenAccountInfo.BlockchainState.BLOCKCHAIN_STATE_EXISTS, info.blockchainState)
        assertEquals(25_000_000L, info.balance)
    }

    @Test
    fun `held streams are held`() {
        val reply = responder().respond("flipcash.event.v1.EventStreaming/StreamEvents", ByteArray(0))
        assertIs<ScriptedReply.Hold>(reply)
        assertEquals("held", reply.outcome)
    }

    @Test
    fun `an open-accounts intent is accepted once and a payment intent is refused`() {
        val responder = responder()
        val refused = responder.respond(submit, OcpTransactionService.SubmitIntentRequest.getDefaultInstance().toByteArray())
        assertIs<ScriptedReply.Refused>(refused)
        assertEquals("violation", refused.outcome)
        assertIs<ScriptedReply.Response>(responder.respond(submit, openAccountsRequest()))
        // The scenario scripts exactly one acceptance.
        assertIs<ScriptedReply.Violation>(responder.respond(submit, openAccountsRequest()))
    }

    @Test
    fun `send fails once, succeeds on the retry, and a third send is a violation`() {
        val responder = responder()
        val id = ByteArray(16) { 7 }
        val first = responder.respond(send, sendRequest(id))
        assertIs<ScriptedReply.Failure>(first)
        assertEquals(Status.Code.UNAVAILABLE, first.code)
        responder.allowRetry()
        assertIs<ScriptedReply.Response>(responder.respond(send, sendRequest(id)))
        assertIs<ScriptedReply.Violation>(responder.respond(send, sendRequest(id)))
    }

    @Test
    fun `a second send before the user's retry is a violation and is not counted`() {
        val responder = responder()
        val id = ByteArray(16) { 7 }
        assertIs<ScriptedReply.Failure>(responder.respond(send, sendRequest(id)))
        // The app resent on its own: the gate is still closed.
        assertIs<ScriptedReply.Violation>(responder.respond(send, sendRequest(id)))
        // The refused resend did not use up the retry's turn.
        responder.allowRetry()
        assertIs<ScriptedReply.Response>(responder.respond(send, sendRequest(id)))
    }

    @Test
    fun `the retry gate opens only inside the dispatched click`() {
        val id = ByteArray(16) { 7 }
        fun afterFailedSend() = responder().also { assertIs<ScriptedReply.Failure>(it.respond(send, sendRequest(id))) }

        // A send that lands while the click is still queued, before its runnable runs, is early.
        var queued: ScriptedReply? = null
        afterFailedSend().let { r -> r.retryTap({ run -> queued = r.respond(send, sendRequest(id)); run() }, { true }) }
        assertIs<ScriptedReply.Violation>(queued)
        // A click that returns false fails and closes the gate, even if a send landed inside it.
        afterFailedSend().let { r ->
            var landed: ScriptedReply? = null
            assertFailsWith<IllegalStateException> {
                r.retryTap({ it() }, { false.also { landed = r.respond(send, sendRequest(id)) } })
            }
            assertIs<ScriptedReply.Response>(landed)
            assertIs<ScriptedReply.Violation>(r.respond(send, sendRequest(id)))
        }
        // A click that throws, or a dispatcher that never runs it, fails on the caller's thread.
        afterFailedSend().let { r -> assertFailsWith<IllegalArgumentException> { r.retryTap({ it() }, { throw IllegalArgumentException() }) } }
        afterFailedSend().let { r -> assertFailsWith<IllegalStateException> { r.retryTap({}, { true }) } }
        // A click that dispatches admits the resend it triggers, even one that lands before it returns.
        var resend: ScriptedReply? = null
        afterFailedSend().let { r -> r.retryTap({ it() }, { true.also { resend = r.respond(send, sendRequest(id)) } }) }
        assertIs<ScriptedReply.Response>(resend)
    }

    @Test
    fun `a retry that changes the client message id is a violation`() {
        val responder = responder()
        responder.respond(send, sendRequest(ByteArray(16) { 7 }))
        responder.allowRetry()
        assertIs<ScriptedReply.Violation>(responder.respond(send, sendRequest(ByteArray(16) { 8 })))
    }

    @Test
    fun `a retry with the same id and changed content does not consume the retry`() {
        val original = sendRequest(ByteArray(16) { 7 })
        val changed = MessagingService.SendMessageRequest.parseFrom(original).toBuilder()
            .setContent(0, MessagingModel.Content.newBuilder().setText(MessagingModel.TextContent.newBuilder().setText("Bye")))
            .build().toByteArray()
        for (record in listOf(false, true)) {
            val responder = responder(record)
            assertIs<ScriptedReply.Failure>(responder.respond(send, original))
            responder.allowRetry()
            assertIs<ScriptedReply.Violation>(responder.respond(send, changed))
            assertIs<ScriptedReply.Response>(responder.respond(send, original))
        }
    }

    @Test
    fun `a send without a client message id or for another chat is a violation`() {
        assertIs<ScriptedReply.Violation>(responder().respond(send, sendRequest(ByteArray(0))))
        assertIs<ScriptedReply.Violation>(
            responder().respond(send, sendRequest(ByteArray(16) { 7 }, chat = ByteArray(16) { 1 })),
        )
    }

    // endregion

    // region Arming

    private fun arming(
        realChannel: Boolean = false,
        base: String = baseText,
        feature: String = scenarioText,
        allow: String = allowText,
    ): ScriptedArming {
        val log = Files.createTempDirectory("scripted").toFile().resolve("calls.log")
        return ScriptedArming(readAsset = {
            when (it) {
                "e2e/scripted-base.json" -> base
                "e2e/chat-send-retry.json" -> feature
                "e2e/chat-send-retry.allow.json" -> allow
                else -> File(assetDir.parentFile, it).readText()
            }
        }, logFile = log)
            .also { if (realChannel) it.noteRealChannel() }
    }

    @Test
    fun `a known id arms`() {
        val armed = arming().arm("chat-send-retry")
        assertEquals("chat-send-retry", armed.scenario.id)
        assertFalse(armed.isRecording)
        assertTrue(arming().arm("chat-send-retry:record").isRecording)
    }

    @Test
    fun `a record run opens its log with an unscripted marker and a plain run does not`() {
        val plain = arming()
        plain.arm("chat-send-retry")
        assertEquals(emptyList(), plain.armed!!.log.lines())

        val recording = arming()
        recording.arm("chat-send-retry:record")
        assertEquals(listOf("scripted.session/Record unscripted"), recording.armed!!.log.lines())
        // Switching a plain run to a record run before any call is still allowed, and still marked.
        val switched = arming()
        switched.arm("chat-send-retry")
        switched.rearm("chat-send-retry:record")
        assertEquals(listOf(ScriptedArming.RECORD_MARKER_LINE), switched.armed!!.log.lines())
    }

    @Test
    fun `a record run that covered every scripted call still carries the marker`() {
        val recording = arming()
        val armed = recording.arm("chat-send-retry:record")
        val id = ByteArray(16) { 7 }
        armed.resolve(setOf(ChatSendRetryFeature())).allowRetry()
        listOf(armed.responder.respond(send, sendRequest(id)), armed.responder.respond(send, sendRequest(id)))
            .forEach { armed.log.append(send, it.outcome) }
        assertEquals(ScriptedArming.RECORD_MARKER_LINE, armed.log.lines().first())
        assertEquals(0, armed.log.lines().count { it.endsWith(" violation") })
    }

    @Test
    fun `an unknown or malformed id fails closed`() {
        assertFailsWith<ScriptedViolation> { arming().arm("nope") }
        assertFailsWith<ScriptedViolation> { arming().arm("chat-send-retry:other") }
        assertFailsWith<ScriptedViolation> { arming().arm("chat-send-retry:record:x") }
        assertFailsWith<ScriptedViolation> { arming().arm("") }
    }

    @Test
    fun `arming after a real channel was built fails closed`() {
        assertFailsWith<ScriptedViolation> { arming(realChannel = true).arm("chat-send-retry") }
    }

    @Test
    fun `a second arm fails closed and a re-arm after a call is refused`() {
        val arming = arming()
        val armed = arming.arm("chat-send-retry")
        assertFailsWith<ScriptedViolation> { arming.arm("chat-send-retry") }
        assertTrue(arming.rearm("chat-send-retry:record").isRecording)
        arming.armed!!.log.append("x.y.v1.Z/M", "ok")
        assertFailsWith<ScriptedViolation> { arming.rearm("chat-send-retry") }
        assertNotNull(armed)
    }

    @Test
    fun `a real channel built before setup makes arming fail closed`() {
        val process = ScriptedProcessState()
        process.noteRealChannel()
        assertFailsWith<ScriptedViolation> { process.arm("chat-send-retry") { arming() } }
        assertNull(process.arming?.armed)
    }

    @Test
    fun `a process arms once and switches the run on a second arm`() {
        val process = ScriptedProcessState()
        var made = 0
        val newArming = { made++; arming() }
        assertFalse(process.arm("chat-send-retry", newArming).isRecording)
        assertTrue(process.arm("chat-send-retry:record", newArming).isRecording)
        assertEquals(1, made)
        process.noteRealChannel()
        assertFailsWith<ScriptedViolation> { process.arm("chat-send-retry", newArming) }
    }

    // endregion

    // region Scripted login trigger

    private fun link(data: String?, armed: Boolean = true, firstCreation: Boolean = true) =
        ScriptedLogin.linkFor(data, armed, firstCreation) { "KEY" }

    @Test
    fun `the trigger becomes a login link only on an armed first creation`() {
        assertEquals("https://app.flipcash.com/login#e=KEY", link(ScriptedLogin.TRIGGER))
        assertNull(link(ScriptedLogin.TRIGGER, armed = false))
        assertNull(link(ScriptedLogin.TRIGGER, firstCreation = false))
    }

    @Test
    fun `anything but the exact trigger is left alone`() {
        assertNull(link(null))
        assertNull(link("flipcash://e2e-scripted-login/"))
        assertNull(link("flipcash://e2e-scripted-login#e=1"))
        assertNull(link("flipcash://e2e-scripted-login?e=1"))
        assertNull(link("https://app.flipcash.com/e2e-scripted-login"))
        assertNull(link("https://app.flipcash.com/login"))
    }

    @Test
    fun `a refused trigger generates no key`() {
        var generated = 0
        ScriptedLogin.linkFor(ScriptedLogin.TRIGGER, armed = false, firstCreation = true) { generated++; "KEY" }
        ScriptedLogin.linkFor("flipcash://other", armed = true, firstCreation = true) { generated++; "KEY" }
        assertEquals(0, generated)
    }

    @Test
    fun `a generated key is counted in text and differs per run`() {
        val first = ScriptedLogin.newKey()
        assertEquals(2, ScriptedLogin.keyOccurrences("a $first b login#e=$first"))
        assertEquals(0, ScriptedLogin.keyOccurrences("no key here"))
        assertTrue(first.length in 16..24 && first.all { it.isLetterOrDigit() })
        assertTrue(first != ScriptedLogin.newKey())
        assertEquals(0, ScriptedLogin.keyOccurrences("a $first b"))
    }

    // endregion

    // region Launch cross-check

    @Test
    fun `an armed launch needs both extras and the armed id`() {
        assertNull(scriptedLaunchProblem("chat-send-retry", true, "chat-send-retry"))
        assertNotNull(scriptedLaunchProblem("chat-send-retry", false, "chat-send-retry"))
        assertNotNull(scriptedLaunchProblem("chat-send-retry", true, null))
        assertNotNull(scriptedLaunchProblem("chat-send-retry", true, "other"))
    }

    @Test
    fun `an unarmed launch carries neither extra`() {
        assertNull(scriptedLaunchProblem(null, false, null))
        assertNotNull(scriptedLaunchProblem(null, true, null))
        assertNotNull(scriptedLaunchProblem(null, false, "chat-send-retry"))
    }

    private fun extrasProblem(armedId: String?, extras: Map<String, Any?>) =
        scriptedLaunchProblem(armedId, has = { it in extras }, get = { extras[it] })

    @Test
    fun `an extra of the wrong type or an explicit null is malformed, armed or not`() {
        val ui = ScriptedArming.EXTRA_UI_TESTING
        val scenario = ScriptedArming.EXTRA_SCENARIO
        listOf<String?>(null, "chat-send-retry").forEach { armed ->
            assertNotNull(extrasProblem(armed, mapOf(ui to "true", scenario to "chat-send-retry")), "string ui_testing")
            assertNotNull(extrasProblem(armed, mapOf(ui to null, scenario to "chat-send-retry")), "null ui_testing")
            assertNotNull(extrasProblem(armed, mapOf(ui to true, scenario to 7)), "int e2e_scenario")
            assertNotNull(extrasProblem(armed, mapOf(ui to true, scenario to null)), "null e2e_scenario")
            assertNotNull(extrasProblem(armed, mapOf(scenario to null)), "null e2e_scenario alone")
        }
    }

    @Test
    fun `well-formed extras and no extras keep the old verdicts`() {
        val ui = ScriptedArming.EXTRA_UI_TESTING
        val scenario = ScriptedArming.EXTRA_SCENARIO
        assertNull(extrasProblem("chat-send-retry", mapOf(ui to true, scenario to "chat-send-retry")))
        assertNotNull(extrasProblem("chat-send-retry", emptyMap()))
        assertNull(extrasProblem(null, emptyMap()))
        assertNull(extrasProblem(null, mapOf(ui to false)))
        assertNotNull(extrasProblem(null, mapOf(ui to true)))
    }

    @Test
    fun `an extra that throws when read is malformed`() {
        val problem = scriptedLaunchProblem(
            armedId = null,
            has = { it == ScriptedArming.EXTRA_SCENARIO },
            get = { throw IllegalStateException("bad parcel") },
        )
        assertNotNull(problem)
    }

    // endregion

    // region Session isolation

    private fun dataDir(seed: String? = null): File {
        val dir = Files.createTempDirectory("data").toFile()
        if (seed != null) File(dir, "shared_prefs").apply { mkdirs() }.resolve("real.xml").writeText(seed)
        return dir
    }

    private val seed = "<map><string name=\"owner\">real-user</string></map>"

    @Test
    fun `an armed launch refuses existing app data and leaves it intact`() {
        val dir = dataDir(seed)
        assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = true) }
        assertEquals(seed, File(dir, "shared_prefs/real.xml").readText())
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
    }

    @Test
    fun `a plain launch with no marker leaves data untouched`() {
        val dir = dataDir(seed)
        assertEquals(ScriptedSessionGuard.Outcome.Untouched, ScriptedSessionGuard.apply(dir, armed = false))
        assertEquals(seed, File(dir, "shared_prefs/real.xml").readText())
    }

    @Test
    fun `a scripted session is wiped by the next plain launch before it can use it`() {
        val dir = dataDir()
        assertEquals(ScriptedSessionGuard.Outcome.Started, ScriptedSessionGuard.apply(dir, armed = true))
        File(dir, "shared_prefs").mkdirs()
        File(dir, "shared_prefs/scripted.xml").writeText("<map/>")
        assertEquals(ScriptedSessionGuard.Outcome.Cleared, ScriptedSessionGuard.apply(dir, armed = false))
        assertFalse(File(dir, "shared_prefs/scripted.xml").exists())
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
    }

    @Test
    fun `a second scripted run starts from a clean slate`() {
        val dir = dataDir()
        ScriptedSessionGuard.apply(dir, armed = true)
        File(dir, "databases").mkdirs()
        File(dir, "databases/old.db").writeText("leftover")
        assertEquals(ScriptedSessionGuard.Outcome.Reset, ScriptedSessionGuard.apply(dir, armed = true))
        assertFalse(File(dir, "databases/old.db").exists())
        assertTrue(File(dir, ScriptedSessionGuard.MARKER).exists())
    }

    private fun writeCredentialsSentinel(dir: File) =
        File(dir, "files/datastore/credentials.preferences_pb").apply {
            parentFile.mkdirs()
            writeText("sentinel")
        }

    @Test
    fun `the next armed launch wipes scripted credentials and keeps the marker`() {
        val dir = scriptedDir()
        val credentials = writeCredentialsSentinel(dir)
        assertEquals(ScriptedSessionGuard.Outcome.Reset, ScriptedSessionGuard.apply(dir, armed = true))
        assertFalse(credentials.exists())
        assertEquals(ScriptedSessionGuard.MARKER_CONTENT, File(dir, ScriptedSessionGuard.MARKER).readText())
    }

    @Test
    fun `the next plain launch wipes scripted credentials and removes the marker`() {
        val dir = scriptedDir()
        val credentials = writeCredentialsSentinel(dir)
        assertEquals(ScriptedSessionGuard.Outcome.Cleared, ScriptedSessionGuard.apply(dir, armed = false))
        assertFalse(credentials.exists())
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
    }

    @Test
    fun `neither launch wipes credentials without a scripted marker`() {
        val dir = dataDir()
        val credentials = writeCredentialsSentinel(dir)
        assertEquals(ScriptedSessionGuard.Outcome.Untouched, ScriptedSessionGuard.apply(dir, armed = false))
        assertEquals("sentinel", credentials.readText())
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
        assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = true) }
        assertEquals("sentinel", credentials.readText())
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
    }

    @Test
    fun `a marker that is not exactly the scripted one wipes nothing and refuses the launch`() {
        listOf("", "scripted", "scripted\nextra\n", "real-user\n").forEach { content ->
            listOf(true, false).forEach { armed ->
                val dir = dataDir(seed)
                File(dir, ScriptedSessionGuard.MARKER).writeText(content)
                assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed) }
                assertEquals(seed, File(dir, "shared_prefs/real.xml").readText(), "content '$content' armed=$armed")
            }
        }
    }

    @Test
    fun `a marker that is a directory wipes nothing and refuses the launch`() {
        val dir = dataDir(seed)
        File(dir, ScriptedSessionGuard.MARKER).mkdirs()
        assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = false) }
        assertEquals(seed, File(dir, "shared_prefs/real.xml").readText())
    }

    @Test
    fun `a wiped directory that links outside the data dir wipes nothing and refuses the launch`() {
        val dir = dataDir()
        ScriptedSessionGuard.apply(dir, armed = true)
        val outside = dataDir(seed).resolve("shared_prefs")
        Files.createSymbolicLink(File(dir, "shared_prefs").toPath(), outside.toPath())
        assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = false) }
        assertEquals(seed, File(outside, "real.xml").readText())
    }

    @Test
    fun `a link inside a wiped directory is removed and what it points at survives`() {
        val dir = dataDir()
        ScriptedSessionGuard.apply(dir, armed = true)
        val outside = Files.createTempDirectory("unrelated").toFile()
        File(outside, "keep.txt").writeText("keep")
        val wiped = File(dir, "files").apply { mkdirs() }
        File(wiped, "own.txt").writeText("scripted")
        Files.createSymbolicLink(File(wiped, "nested-link").toPath(), outside.toPath())

        assertEquals(ScriptedSessionGuard.Outcome.Cleared, ScriptedSessionGuard.apply(dir, armed = false))

        assertFalse(wiped.exists())
        assertEquals("keep", File(outside, "keep.txt").readText())
    }

    /** Real files, with one step made to fail. */
    private class Failing(
        private val failRead: Boolean = false,
        private val failList: Boolean = false,
        private val failWrite: Boolean = false,
        private val failDelete: Boolean = false,
        private val failWipe: Boolean = false,
        private val deleteLeavesMarker: Boolean = false,
        private val failResolve: Boolean = false,
        /** Throws from `exists` for a path with this name. */
        private val failExistsOn: String? = null,
        /** Throws from `exists` for the marker once `delete` has run, as the post-delete check. */
        private val failExistsAfterDelete: Boolean = false,
    ) : ScriptedSessionGuard.FileOps by ScriptedSessionGuard.FileOps.Real {
        var wipes = 0
        private var deleted = false

        override fun exists(file: File): Boolean {
            if (file.name == failExistsOn) throw java.io.IOException("cannot check")
            if (failExistsAfterDelete && deleted && file.name == ScriptedSessionGuard.MARKER) {
                throw java.io.IOException("cannot check after delete")
            }
            return ScriptedSessionGuard.FileOps.Real.exists(file)
        }

        override fun readText(file: File): String =
            if (failRead) throw java.io.IOException("unreadable") else file.readText()

        override fun isInside(parent: File, child: File): Boolean =
            if (failResolve) throw java.io.IOException("cannot resolve") else ScriptedSessionGuard.FileOps.Real.isInside(parent, child)

        override fun list(dir: File): Array<String>? = if (failList) null else dir.list()
        override fun writeText(file: File, text: String) {
            if (failWrite) throw java.io.IOException("read-only") else file.writeText(text)
        }

        override fun delete(file: File): Boolean = if (failDelete) false else {
            deleted = true
            if (!deleteLeavesMarker) file.delete()
            true
        }

        override fun deleteRecursively(dir: File): Boolean {
            wipes++
            return if (failWipe) false else dir.deleteRecursively()
        }
    }

    private fun scriptedDir(): File = dataDir().also { ScriptedSessionGuard.apply(it, armed = true) }

    @Test
    fun `an unreadable marker refuses the launch and wipes nothing`() {
        val dir = scriptedDir()
        File(dir, "shared_prefs").mkdirs()
        val ops = Failing(failRead = true)
        assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = false, ops = ops) }
        assertEquals(0, ops.wipes)
        assertTrue(File(dir, "shared_prefs").exists())
    }

    @Test
    fun `a wiped directory whose path cannot be resolved wipes nothing and refuses the launch`() {
        val dir = scriptedDir()
        File(dir, "shared_prefs").mkdirs()
        File(dir, "shared_prefs/scripted.xml").writeText("<map/>")
        val ops = Failing(failResolve = true)
        assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = false, ops = ops) }
        assertEquals(0, ops.wipes)
        assertTrue(File(dir, "shared_prefs/scripted.xml").exists())
    }

    @Test
    fun `a failed list of existing data refuses an armed launch with no marker`() {
        val dir = dataDir(seed)
        assertFailsWith<ScriptedViolation> {
            ScriptedSessionGuard.apply(dir, armed = true, ops = Failing(failList = true))
        }
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
        assertEquals(seed, File(dir, "shared_prefs/real.xml").readText())
    }

    @Test
    fun `a marker that cannot be written refuses the launch`() {
        val dir = dataDir()
        assertFailsWith<ScriptedViolation> {
            ScriptedSessionGuard.apply(dir, armed = true, ops = Failing(failWrite = true))
        }
    }

    @Test
    fun `a marker that cannot be deleted, or is left behind, refuses the launch`() {
        listOf(Failing(failDelete = true), Failing(deleteLeavesMarker = true)).forEach { ops ->
            val dir = scriptedDir()
            assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = false, ops = ops) }
            assertTrue(File(dir, ScriptedSessionGuard.MARKER).exists())
        }
    }

    @Test
    fun `a wipe that fails refuses the launch and keeps the marker`() {
        val dir = scriptedDir()
        File(dir, "databases").mkdirs()
        File(dir, "databases/old.db").writeText("leftover")
        assertFailsWith<ScriptedViolation> {
            ScriptedSessionGuard.apply(dir, armed = true, ops = Failing(failWipe = true))
        }
        assertTrue(File(dir, ScriptedSessionGuard.MARKER).exists())
    }

    @Test
    fun `a check that cannot tell whether the marker exists refuses the launch and keeps the marker and data`() {
        listOf(true, false).forEach { armed ->
            val dir = scriptedDir()
            File(dir, "shared_prefs").mkdirs()
            File(dir, "shared_prefs/scripted.xml").writeText("<map/>")
            val ops = Failing(failExistsOn = ScriptedSessionGuard.MARKER)
            assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed, ops) }
            assertEquals(0, ops.wipes)
            assertEquals(ScriptedSessionGuard.MARKER_CONTENT, File(dir, ScriptedSessionGuard.MARKER).readText())
            assertTrue(File(dir, "shared_prefs/scripted.xml").exists())
        }
    }

    @Test
    fun `a check that cannot tell whether a wiped directory exists wipes nothing and refuses the launch`() {
        val dir = scriptedDir()
        File(dir, "databases").mkdirs()
        File(dir, "databases/old.db").writeText("leftover")
        File(dir, "shared_prefs").mkdirs()
        File(dir, "shared_prefs/scripted.xml").writeText("<map/>")
        val ops = Failing(failExistsOn = "databases")
        assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = false, ops = ops) }
        assertEquals(0, ops.wipes)
        assertTrue(File(dir, ScriptedSessionGuard.MARKER).exists())
        assertTrue(File(dir, "databases/old.db").exists())
        assertTrue(File(dir, "shared_prefs/scripted.xml").exists())
    }

    @Test
    fun `a check that cannot tell whether existing data is there refuses an armed launch without a marker`() {
        val dir = dataDir(seed)
        assertFailsWith<ScriptedViolation> {
            ScriptedSessionGuard.apply(dir, armed = true, ops = Failing(failExistsOn = "shared_prefs"))
        }
        assertFalse(File(dir, ScriptedSessionGuard.MARKER).exists())
        assertEquals(seed, File(dir, "shared_prefs/real.xml").readText())
    }

    @Test
    fun `a check that cannot tell after the marker was deleted refuses the launch`() {
        val dir = scriptedDir()
        assertFailsWith<ScriptedViolation> {
            ScriptedSessionGuard.apply(dir, armed = false, ops = Failing(failExistsAfterDelete = true))
        }
    }

    @Test
    fun `only a missing path is absent for the real filesystem check`() {
        val real = ScriptedSessionGuard.FileOps.Real
        val dir = dataDir()
        assertFalse(real.exists(File(dir, "missing")))
        File(dir, "plain").writeText("x")
        File(dir, "folder").mkdirs()
        assertTrue(real.exists(File(dir, "plain")))
        assertTrue(real.exists(File(dir, "folder")))
        // A dangling link still counts as there.
        Files.createSymbolicLink(File(dir, "dangling").toPath(), File(dir, "nowhere").toPath())
        assertTrue(real.exists(File(dir, "dangling")))
        // Under a regular file the path cannot be resolved: that is an error, not absence.
        assertFailsWith<java.io.IOException> { real.exists(File(dir, "plain/child")) }
    }

    @Test
    fun `an inaccessible parent is an error for the real check and refuses the real launch`() {
        val dir = scriptedDir()
        val locked = dir.toPath()
        val before = Files.getPosixFilePermissions(locked)
        try {
            Files.setPosixFilePermissions(locked, emptySet())
            org.junit.Assume.assumeFalse("permissions do not bind this user", Files.isReadable(locked))
            assertFailsWith<java.io.IOException> {
                ScriptedSessionGuard.FileOps.Real.exists(File(dir, ScriptedSessionGuard.MARKER))
            }
            assertFailsWith<ScriptedViolation> { ScriptedSessionGuard.apply(dir, armed = false) }
        } finally {
            Files.setPosixFilePermissions(locked, before)
        }
        assertEquals(ScriptedSessionGuard.MARKER_CONTENT, File(dir, ScriptedSessionGuard.MARKER).readText())
    }

    // endregion

    // region Server violations

    private class Observer(private val failOnError: Boolean = false) : io.grpc.stub.StreamObserver<ByteArray> {
        val errors = mutableListOf<Throwable>()
        var values = 0
        override fun onNext(value: ByteArray) { values++ }
        override fun onError(t: Throwable) {
            errors += t
            if (failOnError) error("stream gone")
        }
        override fun onCompleted() = Unit
    }

    private class ServerRun(armed: ScriptedArming.Armed) {
        val violations = mutableListOf<String>()
        val logFile = armed.log.file
        val responder = armed.resolve(setOf(ChatSendRetryFeature()))
        val server = ScriptedServer(armed) { violations += it }
    }

    private fun serverRun() = ServerRun(arming().arm("chat-send-retry"))

    private fun breakLog(run: ServerRun) {
        run.logFile.delete()
        run.logFile.mkdirs()
    }

    /** The violations a scripted run can produce: an unlisted method and a third send. */
    private fun violationsOf(run: ServerRun): List<Pair<String, ScriptedReply>> {
        val id = ByteArray(16) { 7 }
        val unknown = "flipcash.account.v1.Account/Surprise"
        run.responder.allowRetry()
        run.responder.respond(send, sendRequest(id))
        run.responder.respond(send, sendRequest(id))
        return listOf(
            unknown to run.responder.respond(unknown, ByteArray(0)),
            send to run.responder.respond(send, sendRequest(id)),
        ).onEach { assertIs<ScriptedReply.Violation>(it.second) }
    }

    @Test
    fun `a violation is logged, answered and reported once`() {
        val run = serverRun()
        try {
            violationsOf(run).forEach { (method, reply) ->
                val out = Observer()
                run.server.finish(method, reply, out)
                assertEquals(Status.Code.FAILED_PRECONDITION, Status.fromThrowable(out.errors.single()).code)
            }
            assertEquals(2, run.violations.size)
            assertTrue(run.violations[0].startsWith("flipcash.account.v1.Account/Surprise: "))
            assertTrue(run.violations[1].startsWith("$send: "))
            assertEquals(listOf("flipcash.account.v1.Account/Surprise violation", "$send violation"), run.logFile.readLines())
        } finally {
            run.server.shutdown()
        }
    }

    @Test
    fun `a violation is reported once even when the log write or the answer throws`() {
        listOf(
            "log" to { run: ServerRun -> breakLog(run); Observer() },
            "answer" to { _: ServerRun -> Observer(failOnError = true) },
            "both" to { run: ServerRun -> breakLog(run); Observer(failOnError = true) },
        ).forEach { (case, setup) ->
            violationsOf(serverRun()).forEach { (method, reply) ->
                val run = serverRun()
                try {
                    val out = setup(run)
                    assertFailsWith<Exception>(case) { run.server.finish(method, reply, out) }
                    assertEquals(1, run.violations.size, case)
                    assertTrue(run.violations.single().startsWith("$method: "), case)
                } finally {
                    run.server.shutdown()
                }
            }
        }
    }

    @Test
    fun `a refused call answers permission denied, is logged as a violation and does not stop the run`() {
        val run = serverRun()
        try {
            val refused = run.responder.respond(submit, OcpTransactionService.SubmitIntentRequest.getDefaultInstance().toByteArray())
            assertIs<ScriptedReply.Refused>(refused)
            val out = Observer()
            run.server.finish(submit, refused, out)
            assertEquals(Status.Code.PERMISSION_DENIED, Status.fromThrowable(out.errors.single()).code)
            assertEquals(listOf("$submit violation"), run.logFile.readLines())
            assertTrue(run.violations.isEmpty())
        } finally {
            run.server.shutdown()
        }
    }

    @Test
    fun `a refused call whose log write fails reports a violation instead of answering quietly`() {
        val run = serverRun()
        try {
            val refused = run.responder.respond(submit, OcpTransactionService.SubmitIntentRequest.getDefaultInstance().toByteArray())
            assertIs<ScriptedReply.Refused>(refused)
            breakLog(run)
            assertFailsWith<Exception> { run.server.finish(submit, refused, Observer()) }
            assertEquals(1, run.violations.size)
            assertTrue(run.violations.single().startsWith("$submit: "))
        } finally {
            run.server.shutdown()
        }
    }

    @Test
    fun `an ordinary answer never reports a violation`() {
        val run = serverRun()
        try {
            val out = Observer()
            run.server.finish(send, run.responder.respond(send, sendRequest(ByteArray(16) { 7 })), out)
            assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(out.errors.single()).code)
            assertTrue(run.violations.isEmpty())
        } finally {
            run.server.shutdown()
        }
    }

    // endregion

    // region Stopping the run

    @Test
    fun `a violation ends the process once, after it is recorded and exported`() {
        val order = mutableListOf<String>()
        stopRun("why", { order += "record" }, { order += "export" }, { order += "terminate" })
        assertEquals(listOf("record", "export", "terminate"), order)
    }

    @Test
    fun `a record or export that throws cannot keep the process alive`() {
        var terminated = 0
        stopRun("why", { error("log gone") }, { error("disk full") }, { terminated++ })
        assertEquals(1, terminated)
    }

    @Test
    fun `a kill that returns or throws falls back to a hard halt`() {
        var halted: Int? = null
        endProcess(kill = { }, halt = { halted = it })
        assertNotNull(halted)
        halted = null
        endProcess(kill = { error("no") }, halt = { halted = it })
        assertNotNull(halted)
    }

    // endregion

    // region Protocol names

    @Test
    fun `scenario methods exist in the pinned protocol jars`() {
        val services = mapOf(
            "flipcash.account.v1.Account" to "com.codeinc.flipcash.gen.account.v1.AccountGrpc",
            "flipcash.profile.v1.Profile" to "com.codeinc.flipcash.gen.profile.v1.ProfileGrpc",
            "flipcash.event.v1.EventStreaming" to "com.codeinc.flipcash.gen.events.v1.EventStreamingGrpc",
            "flipcash.chat.v1.Chat" to "com.codeinc.flipcash.gen.chat.v1.ChatGrpc",
            "flipcash.messaging.v1.Messaging" to "com.codeinc.flipcash.gen.messaging.v1.MessagingGrpc",
            "ocp.account.v1.Account" to "com.codeinc.opencode.gen.account.v1.AccountGrpc",
            "ocp.currency.v1.Currency" to "com.codeinc.opencode.gen.currency.v1.CurrencyGrpc",
            "ocp.transaction.v1.Transaction" to "com.codeinc.opencode.gen.transaction.v1.TransactionGrpc",
        )
        val known = services.mapValues { (_, className) ->
            val descriptor = Class.forName(className).getMethod("getServiceDescriptor").invoke(null) as io.grpc.ServiceDescriptor
            descriptor.methods.map { it.fullMethodName }.toSet()
        }
        val scenario = decode(scenarioText)
        scenario.calls.keys.forEach { method ->
            val service = method.substringBefore('/')
            val names = assertNotNull(known[service], "no generated service for $service")
            assertTrue(method in names, "$method is not in the generated $service")
        }
    }

    // endregion
}
