package com.flipcash.sdk

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PaymentsTest {

    private val chat = "chat-1"
    private val members = mutableSetOf("alice", "bob", "carol")
    private val triggers = Triggers()
    private val gameResult = triggers.register("game-result")
    private val submitted = mutableListOf<List<PaymentRequest>>()
    private val refused = mutableListOf<RefusedEvent>()
    private var rosterReads = 0
    private var clock = 1_000_000.0
    private var failNext: Throwable? = null

    private fun payments(config: PolicyConfig = live()) = Payments(
        config = config,
        triggers = triggers,
        roster = { rosterReads++; yield(); if (it == chat) members.toSet() else emptySet() },
        submitter = {
            submitted += it
            failNext?.let { e -> failNext = null; throw e }
            "intent-${submitted.size}"
        },
        now = { clock },
        onRefused = { refused += it },
    )

    private fun live(perPayment: String = "10.00", perDay: String = "100.00") =
        PolicyConfig(dryRun = false, maxPerPayment = usd(perPayment), maxPerDay = usd(perDay))

    private fun pay(to: String, amount: String, key: String, trigger: Any? = gameResult.from(js("({ id: 'round-1' })"))) =
        PaymentRequest(chat, to, usd(amount), trigger, key)

    @Test
    fun defaultPolicyIsADryRun() = runTest {
        val result = payments(PolicyConfig()).send(listOf(pay("alice", "1.00", "k1"))).single()
        assertEquals("refused", result.status)
        assertEquals("dry-run", result.reason)
        assertTrue(submitted.isEmpty())
        assertEquals(listOf("k1" to "dry-run"), refused.map { it.idempotencyKey to it.reason })
    }

    @Test
    fun aPaymentThatPassesEveryCheckIsSubmittedOnce() = runTest {
        val result = payments().send(listOf(pay("alice", "10.00", "k1"))).single()
        assertEquals("sent", result.status)
        assertEquals("intent-1", result.intentId)
        assertEquals(1, submitted.size)
        assertTrue(refused.isEmpty())
    }

    @Test
    fun noTriggerRefusesWithoutReadingTheRoster() = runTest {
        val desk = payments()
        val otherBot = Triggers().register("game-result")
        val lookAlike: dynamic = js("({ name: 'game-result', id: 'round-1' })")
        val cases = listOf(null, lookAlike, otherBot.from(js("({ id: 'round-1' })")), gameResult)
        cases.forEachIndexed { i, trigger ->
            val result = desk.send(listOf(pay("alice", "1.00", "k$i", trigger))).single()
            assertEquals("no-trigger", result.reason, "case $i")
        }
        assertEquals(0, rosterReads)
        assertTrue(submitted.isEmpty())
    }

    @Test
    fun payeeOutsideTheChatIsRefused() = runTest {
        assertEquals("payee-not-in-chat", payments().send(listOf(pay("mallory", "1.00", "k1"))).single().reason)
        assertTrue(submitted.isEmpty())
    }

    @Test
    fun overThePerPaymentCapIsRefused() = runTest {
        assertEquals("over-payment-cap", payments().send(listOf(pay("alice", "10.01", "k1"))).single().reason)
    }

    @Test
    fun theDailyCapIsARolling24Hours() = runTest {
        val desk = payments(live(perPayment = "20.00", perDay = "25.00"))
        assertEquals("sent", desk.send(listOf(pay("alice", "20.00", "k1"))).single().status)
        clock += Payments.DAY_MILLIS - 1
        assertEquals("over-daily-cap", desk.send(listOf(pay("bob", "5.01", "k2"))).single().reason)
        assertEquals("sent", desk.send(listOf(pay("bob", "5.00", "k3"))).single().status)
        clock += 2
        assertEquals("sent", desk.send(listOf(pay("bob", "20.00", "k4"))).single().status)
    }

    @Test
    fun checksRunInOrderAndDryRunComesLast() = runTest {
        val dry = PolicyConfig(dryRun = true)
        assertEquals("no-trigger", payments(dry).send(listOf(pay("mallory", "99.00", "a", trigger = null))).single().reason)
        assertEquals("payee-not-in-chat", payments(dry).send(listOf(pay("mallory", "99.00", "b"))).single().reason)
        assertEquals("over-payment-cap", payments(dry).send(listOf(pay("alice", "99.00", "c"))).single().reason)
        assertEquals("over-daily-cap", payments(PolicyConfig(true, usd("10.00"), usd("10.00"))).run {
            send(listOf(pay("alice", "6.00", "d"), pay("bob", "6.00", "e"))).first().reason
        })
    }

    @Test
    fun aRepeatedKeyReplaysAndNeverPaysTwice() = runTest {
        val desk = payments()
        val first = desk.send(listOf(pay("alice", "5.00", "k1"))).single()
        val again = desk.send(listOf(pay("alice", "5.00", "k1"))).single()
        val changed = desk.send(listOf(pay("bob", "9.00", "k1"))).single()
        assertEquals(1, submitted.size)
        assertEquals(first.intentId, again.intentId)
        assertTrue(again.replayed && changed.replayed)
        assertEquals("sent", changed.status)
    }

    @Test
    fun concurrentSendsWithOneKeySubmitOnce() = runTest {
        val desk = payments()
        val results = List(3) { async { desk.send(listOf(pay("alice", "5.00", "k1"))).single() } }.awaitAll()
        assertEquals(1, submitted.size)
        assertEquals(listOf(false, true, true), results.map { it.replayed })
        assertTrue(results.all { it.intentId == "intent-1" })
    }

    @Test
    fun concurrentSendsCannotBothFitUnderTheDailyCap() = runTest {
        val desk = payments(live(perPayment = "15.00", perDay = "25.00"))
        val results = listOf("k1" to "alice", "k2" to "bob").map { (key, to) ->
            async { desk.send(listOf(pay(to, "15.00", key))).single() }
        }.awaitAll()
        assertEquals(listOf("sent", "refused"), results.map { it.status })
        assertEquals("over-daily-cap", results[1].reason)
    }

    @Test
    fun aRefusalDoesNotUseUpTheKey() = runTest {
        val desk = payments(live(perPayment = "10.00", perDay = "10.00"))
        desk.send(listOf(pay("alice", "10.00", "k1")))
        assertEquals("over-daily-cap", desk.send(listOf(pay("bob", "10.00", "k2"))).single().reason)
        clock += Payments.DAY_MILLIS
        assertEquals("sent", desk.send(listOf(pay("bob", "10.00", "k2"))).single().status)
    }

    @Test
    fun anAmbiguousFailureKeepsTheKeyAndTheSpend() = runTest {
        val desk = payments(live(perPayment = "10.00", perDay = "15.00"))
        failNext = IllegalStateException("stream reset after SubmitActions")
        assertFailsWith<IllegalStateException> { desk.send(listOf(pay("alice", "10.00", "k1"))) }
        val repeat = desk.send(listOf(pay("alice", "10.00", "k1"))).single()
        assertEquals("unknown", repeat.status)
        assertTrue(repeat.replayed)
        assertEquals("over-daily-cap", desk.send(listOf(pay("bob", "10.00", "k2"))).single().reason)
        assertEquals(1, submitted.size)
    }

    @Test
    fun aFailureBeforeSubmitReleasesTheKeyAndTheSpend() = runTest {
        val desk = payments(live(perPayment = "10.00", perDay = "10.00"))
        failNext = NotSubmittedException("Resolve failed")
        assertFailsWith<NotSubmittedException> { desk.send(listOf(pay("alice", "10.00", "k1"))) }
        assertEquals("sent", desk.send(listOf(pay("alice", "10.00", "k1"))).single().status)
        assertEquals(2, submitted.size)
    }

    @Test
    fun oneBadPayeeRefusesTheWholeBatchBeforeSigning() = runTest {
        val batch = listOf(pay("alice", "5.00", "a"), pay("mallory", "5.00", "b"), pay("carol", "5.00", "c"))
        val results = payments().send(batch)
        assertEquals(List(3) { "payee-not-in-chat" }, results.map { it.reason })
        assertEquals(listOf("a", "b", "c"), refused.map { it.idempotencyKey })
        assertTrue(submitted.isEmpty())

        val overCap = payments().send(listOf(pay("alice", "5.00", "d"), pay("bob", "10.50", "e")))
        assertEquals(listOf("over-payment-cap", "over-payment-cap"), overCap.map { it.reason })
        assertTrue(submitted.isEmpty())
    }

    @Test
    fun aBatchGoesOutAsOneSubmit() = runTest {
        val results = payments().send(listOf(pay("alice", "5.00", "a"), pay("bob", "3.00", "b"), pay("carol", "1.00", "c")))
        assertEquals(1, submitted.size)
        assertEquals(listOf("alice", "bob", "carol"), submitted.single().map { it.to })
        assertTrue(results.all { it.status == "sent" && it.intentId == "intent-1" })
    }

    @Test
    fun aBatchMixingUsedAndNewKeysThrowsWithoutPaying() = runTest {
        val desk = payments()
        desk.send(listOf(pay("alice", "5.00", "a")))
        val error = assertFailsWith<IllegalArgumentException> {
            desk.send(listOf(pay("alice", "5.00", "a"), pay("bob", "5.00", "b")))
        }
        assertTrue("a" in error.message.orEmpty())
        assertEquals(1, submitted.size)
        val replay = desk.send(listOf(pay("alice", "5.00", "a")))
        assertTrue(replay.single().replayed)
    }

    @Test
    fun malformedBatchesThrow() = runTest {
        val desk = payments()
        assertFailsWith<IllegalArgumentException> { desk.send(emptyList()) }
        assertFailsWith<IllegalArgumentException> { desk.send(List(11) { pay("alice", "1.00", "k$it") }) }
        assertFailsWith<IllegalArgumentException> { desk.send(listOf(pay("alice", "1.00", "k"), pay("bob", "1.00", "k"))) }
        assertFailsWith<IllegalArgumentException> { desk.send(listOf(pay("alice", "1.00", "a"), pay("alice", "1.00", "b"))) }
        // One intent names one chat in its metadata, so a batch can't span two.
        val otherChat = PaymentRequest("chat-2", "bob", usd("1.00"), gameResult.from(js("({ id: 'r' })")), "b")
        assertFailsWith<IllegalArgumentException> { desk.send(listOf(pay("alice", "1.00", "a"), otherChat)) }
        assertTrue(submitted.isEmpty())
    }

    @Test
    fun paymentRequestsAreReadStrictly() {
        val ref = gameResult.from(js("({ id: 7 })"))
        val source: dynamic = js("({ chat: 'c', to: 'u', idempotencyKey: 'k' })")
        source.amount = usd("1.00")
        source.trigger = ref
        val ok = PaymentRequest.from(source, "send()")
        assertEquals("7", (ok.trigger as TriggerRef).id)
        val noTrigger: dynamic = js("({ chat: 'c', to: 'u', idempotencyKey: 'k' })")
        noTrigger.amount = usd("1.00")
        assertEquals(null, PaymentRequest.from(noTrigger, "send()").trigger)
        listOf(
            "({ chat: 'c', to: 'u', amount: '1.00', idempotencyKey: 'k' })",
            "({ chat: 'c', to: 'u', idempotencyKey: 'k' })",
            "({ chat: '', to: 'u', idempotencyKey: 'k' })",
            "({ chat: 'c', to: 'u', idempotencyKey: 'k', amont: 1 })",
        ).forEach { source ->
            assertFailsWith<IllegalArgumentException>(source) { PaymentRequest.from(js("eval")(source), "send()") }
        }
    }

    @Test
    fun aTriggerFromAnEventPaysOnlyInThatEventsChat() = runTest {
        val payments = payments()
        val elsewhere = gameResult.from(MessageEvent("chat-2", "42", null, "gg", edited = false))
        val elsewhereById = gameResult.from(js("({ id: 'round-2', chatId: 'chat-2' })"))
        val here = gameResult.from(BoostEvent(chat, "43", "🔥", User("bob"), usd("1.00"), usd("1.00")))
        assertEquals("43", here.id, "a boost's messageId stands in for the id")

        // alice is a member of chat-1, so only the trigger's chat can refuse these.
        assertEquals("payee-not-in-chat", payments.send(listOf(pay("alice", "1.00", "a", elsewhere))).single().reason)
        assertEquals("payee-not-in-chat", payments.send(listOf(pay("alice", "1.00", "b", elsewhereById))).single().reason)
        assertEquals(0, submitted.size)
        assertEquals(listOf("payee-not-in-chat", "payee-not-in-chat"), refused.map { it.reason })

        assertEquals("sent", payments.send(listOf(pay("alice", "1.00", "c", here))).single().status)
        assertEquals("sent", payments.send(listOf(pay("bob", "1.00", "d", gameResult.from(js("({ id: 7 })"))))).single().status, "no chatId, no binding")
    }

    @Test
    fun policyIsReadStrictly() {
        val default = PolicyConfig.from(undefined)
        assertTrue(default.dryRun)
        assertEquals(usd("10.00"), default.maxPerPayment)
        assertEquals(usd("100.00"), default.maxPerDay)
        listOf(
            "({ maxPerday: 1 })",
            "({ dryRun: 'false' })",
            "({ payees: 'anyone' })",
            "({ maxPerPayment: '5.00' })",
        ).forEach { source ->
            assertFailsWith<IllegalArgumentException>(source) { PolicyConfig.from(js("eval")(source)) }
        }
        assertFailsWith<IllegalArgumentException> { PolicyConfig(false, usd("10.00"), usd("1000.01")) }
        assertFailsWith<IllegalArgumentException> { PolicyConfig(false, usd("50.00"), usd("20.00")) }
        assertFailsWith<IllegalArgumentException> { PolicyConfig(false, usd("0"), usd("20.00")) }
    }
}
