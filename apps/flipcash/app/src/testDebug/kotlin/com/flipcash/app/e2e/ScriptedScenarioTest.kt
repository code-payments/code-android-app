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
    private val assetDir = File("src/debug/assets/e2e")
    private val scenarioText = File(assetDir, "chat-send-retry.json").readText()
    private val allowText = File(assetDir, "chat-send-retry.allow.json").readText()

    private val userFlags = "flipcash.account.v1.Account/GetUserFlags"
    private val setDisplayName = "flipcash.profile.v1.Profile/SetDisplayName"
    private val send = "flipcash.messaging.v1.Messaging/SendMessage"
    private val submit = "ocp.transaction.v1.Transaction/SubmitIntent"

    private fun responder(record: Boolean = false, allow: String = allowText) =
        ScriptedResponder(ScriptedScenario.decode(scenarioText), ScriptedAllowlist.decode(allow), record)

    private fun sendRequest(clientId: ByteArray, chat: ByteArray = ByteArray(16) { 0x0c }): ByteArray =
        MessagingService.SendMessageRequest.newBuilder()
            .setChatId(Common.ChatId.newBuilder().setValue(ByteString.copyFrom(chat)))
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
        val scenario = ScriptedScenario.decode(scenarioText)
        assertEquals("chat-send-retry", scenario.id)
        assertEquals(25_000_000L, scenario.balance.usdfQuarks)
        assertEquals(14, scenario.rpc.size)
        assertTrue(scenario.rpc.getValue("flipcash.messaging.v1.Messaging/GetDelta").optional)
        // Android scripts one more method than the shared 14, from its own platform data.
        assertEquals(15, scenario.calls.size)
        assertEquals("registeredUserFlags", scenario.calls.getValue(userFlags).reply)
        assertFalse(userFlags in scenario.rpc)
    }

    @Test
    fun `the bundled allowlist is the measured fourteen and never repeats a scripted method`() {
        val allowlist = ScriptedAllowlist.decode(allowText)
        assertEquals(14, allowlist.unimplemented.size)
        assertEquals(14, allowlist.unimplemented.toSet().size)
        assertTrue(allowlist.unimplemented.intersect(ScriptedScenario.decode(scenarioText).calls.keys).isEmpty())
        assertFalse(userFlags in allowlist.unimplemented)
        assertFalse("flipcash.profile.v1.Profile/SetDisplayName" in allowlist.unimplemented)
    }

    @Test
    fun `platform data with an unknown platform, a repeated method or a bad optional is a violation`() {
        val platforms = "\"platforms\""
        val unknown = scenarioText.replace("\"android\": {", "\"web\": {")
        assertFailsWith<ScriptedViolation> { ScriptedScenario.decode(unknown) }
        val repeats = scenarioText.replace(userFlags, "flipcash.account.v1.Account/Login")
        assertFailsWith<ScriptedViolation> { ScriptedScenario.decode(repeats) }
        val optionalPlatformMethod = scenarioText.replace(
            "\"optional\": [",
            "\"optional\": [\"$userFlags\",",
        )
        assertFailsWith<ScriptedViolation> { ScriptedScenario.decode(optionalPlatformMethod) }
        assertTrue(platforms in scenarioText)
    }

    @Test
    fun `an unknown key is a violation`() {
        assertFailsWith<ScriptedViolation> {
            ScriptedScenario.decode(scenarioText.replaceFirst("\"schema\"", "\"surprise\": 1, \"schema\""))
        }
    }

    @Test
    fun `a wrong schema is a violation`() {
        assertFailsWith<ScriptedViolation> {
            ScriptedScenario.decode(scenarioText.replaceFirst(Regex("\"schema\"\\s*:\\s*1"), "\"schema\": 2"))
        }
    }

    @Test
    fun `an unknown reply name is a violation`() {
        assertFailsWith<ScriptedViolation> {
            ScriptedScenario.decode(scenarioText.replace("\"openAccountsOnly\"", "\"somethingElse\""))
        }
    }

    @Test
    fun `an unknown script status is a violation`() {
        assertFailsWith<ScriptedViolation> {
            ScriptedScenario.decode(scenarioText.replace("\"unavailable\"", "\"gone\""))
        }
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
        assertIs<ScriptedReply.Response>(responder.respond(send, sendRequest(id)))
        assertIs<ScriptedReply.Violation>(responder.respond(send, sendRequest(id)))
    }

    @Test
    fun `a retry that changes the client message id is a violation`() {
        val responder = responder()
        responder.respond(send, sendRequest(ByteArray(16) { 7 }))
        assertIs<ScriptedReply.Violation>(responder.respond(send, sendRequest(ByteArray(16) { 8 })))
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

    private fun arming(realChannel: Boolean = false): ScriptedArming {
        val log = Files.createTempDirectory("scripted").toFile().resolve("calls.log")
        return ScriptedArming(readAsset = { File(assetDir.parentFile, it).readText() }, logFile = log)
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
        val scenario = ScriptedScenario.decode(scenarioText)
        scenario.calls.keys.forEach { method ->
            val service = method.substringBefore('/')
            val names = assertNotNull(known[service], "no generated service for $service")
            assertTrue(method in names, "$method is not in the generated $service")
        }
    }

    // endregion
}
