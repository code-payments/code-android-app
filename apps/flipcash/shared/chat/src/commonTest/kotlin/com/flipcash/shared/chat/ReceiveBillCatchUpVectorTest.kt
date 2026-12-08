package com.flipcash.shared.chat

import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.internal.BillCandidate
import com.flipcash.shared.chat.internal.ReceiveBillGate
import com.flipcash.shared.chat.testing.JSONArray
import com.flipcash.shared.chat.testing.JSONObject
import com.flipcash.shared.chat.testing.readFixture
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `receive_bill_catch_up.json`, synced from the orchestrator's `test-vectors/`. A failure here is
 * a real regression or a cross-platform decision to make in the canonical fixture, never a local
 * edit.
 *
 * The replay is the app's decision path without the stream: the gate decides, and the suppression
 * the chat screen applies (flag, sheet on top, a bill already up) comes after it, as in
 * `ChatCashBillEffect`. Writes land in a simulated store first, so "stored before this write" and
 * the recovery read see what the database would.
 */
class ReceiveBillCatchUpVectorTest {

    private class Msg(
        val id: Long,
        val tsMs: Long,
        val chat: ChatId,
        val billable: Boolean,
    ) {
        fun candidate() = BillCandidate(id, tsMs, billable)
    }

    private class Run(initial: JSONObject?) {
        /** The injected monotonic clock, in milliseconds; an `elapse` step advances it. */
        var clockMs = 0L
        val gate = ReceiveBillGate(elapsedRealtimeMs = { clockMs })
        val store = HashMap<ChatId, LinkedHashMap<Long, Msg>>()
        val bills = ArrayList<Long>()
        var flagOn = true
        var sheet = false
        var billUp = false

        init {
            if (initial != null) {
                if (initial.has("flag")) flagOn = initial.getBoolean("flag")
                if (initial.has("stored")) write(messages(initial.getJSONArray("stored")))
            }
        }

        fun write(messages: List<Msg>) {
            for (m in messages) store.getOrPut(m.chat) { LinkedHashMap() }[m.id] = m
        }

        fun stored(msg: Msg) = store[msg.chat]?.containsKey(msg.id) == true

        /** What the chat screen does with a payment the gate said bills. */
        fun offer(id: Long?) {
            if (id == null) return
            if (!flagOn || sheet || billUp) return
            bills += id
            billUp = true
        }

        fun step(step: JSONObject) {
            val key = step.keys().asSequence().single()
            when (key) {
                "open" -> gate.setActiveChat(chat(step.getString(key)))
                "leave" -> gate.setActiveChat(null)
                "background" -> gate.setForeground(false)
                "foreground" -> gate.setForeground(true)
                "ping" -> gate.onPing(step.getLong(key) * 1_000)
                "elapse" -> clockMs += step.getLong(key) * 1_000
                "drop" -> Unit
                "sheet" -> sheet = step.getBoolean(key)
                "billDismissed" -> billUp = false
                "live" -> {
                    val msg = message(step.getJSONObject(key))
                    val storedBefore = stored(msg)
                    write(listOf(msg))
                    if (gate.live(msg.chat, msg.candidate(), storedBefore)) offer(msg.id)
                }
                "catchUp" -> {
                    val catchUp = step.getJSONObject(key)
                    write(messages(catchUp.getJSONArray("messages")))
                    val trigger = catchUp.getString("trigger")
                    if (trigger == "reconnect" || trigger == "gapFill") recover()
                }
                "page", "sideWrite" -> write(messages(step.getJSONArray(key)))
                else -> error("unknown step `$key`")
            }
        }

        private fun recover() {
            val chat = gate.watching ?: return
            val stored = store[chat]?.values.orEmpty().map { it.candidate() }
            offer(gate.recover(chat, stored))
        }
    }

    @Test
    fun `receive bill decisions match the cross-platform vectors`() {
        val cases = JSONObject(readFixture("receive_bill_catch_up.json")).getJSONArray("cases")
        assertEquals(41, cases.length(), "vector count")
        val failures = ArrayList<String>()
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val run = Run(case.optJSONObject("initial"))
            val steps = case.getJSONArray("steps")
            for (s in 0 until steps.length()) run.step(steps.getJSONObject(s))
            val expected = case.getJSONArray("expectedBills").let { a -> (0 until a.length()).map { a.getInt(it).toLong() } }
            if (expected != run.bills) failures += "${case.getString("name")}: expected $expected, billed ${run.bills}"
        }
        assertEquals(emptyList<String>(), failures)
    }

    private companion object {
        fun chat(name: String) = ChatId(hex = name)

        fun messages(array: JSONArray): List<Msg> = (0 until array.length()).map { message(array.getJSONObject(it)) }

        fun message(json: JSONObject): Msg {
            val kind = json.getString("kind")
            val fromOther = json.getString("from") == "other"
            val toSelf = if (json.has("toSelf")) json.getBoolean("toSelf") else true
            return Msg(
                id = json.getLong("id"),
                tsMs = json.getLong("ts") * 1_000,
                chat = chat(if (json.has("chat")) json.getString("chat") else "c1"),
                billable = kind == "cash" && fromOther && toSelf,
            )
        }
    }
}
