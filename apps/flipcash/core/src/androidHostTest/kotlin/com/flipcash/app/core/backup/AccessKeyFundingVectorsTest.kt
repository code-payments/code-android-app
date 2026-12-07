package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyFunding.Charge
import com.flipcash.app.core.backup.AccessKeyFunding.Check
import com.flipcash.app.core.backup.AccessKeyFunding.FeedItem
import com.flipcash.app.core.backup.AccessKeyFunding.FeedKind
import com.flipcash.app.core.backup.AccessKeyFunding.FeedState
import com.flipcash.app.core.backup.AccessKeyFunding.IntentStatus
import com.flipcash.app.core.backup.AccessKeyFunding.RequestState
import com.flipcash.app.core.backup.AccessKeyFunding.Resolution
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * `test-vectors/access_key_funding.json`, a verbatim copy of the orchestrator's canonical fixture
 * that iOS runs too. A failure here is either a regression in [AccessKeyFunding] or a rule change
 * that has to be made in the canonical fixture and re-synced to both platforms, never a local edit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class AccessKeyFundingVectorsTest {

    private val fixture = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("access_key_funding.json")!!
            .bufferedReader().use { it.readText() }
    )

    @Test
    fun `constants match the fixture`() {
        val constants = fixture.getJSONObject("constants")
        assertEquals(constants.getLong("hold_timeout_s").seconds, AccessKeyFunding.HoldTimeout)
        assertEquals(constants.getLong("hold_cap_s").seconds, AccessKeyBackupCoordinator.HoldCap)
        assertEquals(constants.getString("top_up_dust_floor_quarks").toULong(), AccessKeyFunding.TopUpDustFloorQuarks)
        assertEquals(constants.getLong("cursor_grace_s").seconds, AccessKeyFunding.CursorGrace)
    }

    @Test
    fun `holdings are funded at one raw quark`() {
        val failures = cases("holdings").mapNotNull { case ->
            val actual = AccessKeyFunding.isFunded(quarks(case.getJSONArray("holdings")))
            val expected = case.getBoolean("expected_funded")
            "${case.getString("id")}: expected $expected, got $actual".takeIf { actual != expected }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun `holds resolve as the fixture says`() {
        val failures = cases("hold_resolution").mapNotNull { case ->
            // Android applies the cap around resolve, in the coordinator, after the server's answers.
            val sinceAnchor = case.getLong("since_anchor_s").seconds
            val resolved = AccessKeyFunding.resolve(
                intentStatus = when (val status = case.optString("intent_status").takeUnless { case.isNull("intent_status") }) {
                    "OK" -> IntentStatus.Ok
                    "ALREADY_PAID" -> IntentStatus.AlreadyPaid
                    null -> null
                    else -> error("unknown intent_status $status")
                },
                payerRecordPaid = case.getBoolean("payer_record_paid"),
                charge = when (val charge = case.getString("charge")) {
                    "authorized" -> Charge.Authorized
                    "declined" -> Charge.Declined
                    "cancelled" -> Charge.Cancelled
                    "top_up_failed" -> Charge.TopUpFailed
                    else -> error("unknown charge $charge")
                },
                requestState = when (val state = case.getString("request_state")) {
                    "open" -> RequestState.Open
                    "closed" -> RequestState.Closed
                    "expired" -> RequestState.Expired
                    "completed" -> RequestState.Completed
                    "missing" -> RequestState.Missing
                    "unknown" -> RequestState.Unknown
                    else -> error("unknown request_state $state")
                },
                topUpPending = case.getBoolean("top_up_pending"),
                sinceAnchor = sinceAnchor,
            )
            val actual = AccessKeyBackupCoordinator.capped(resolved, sinceAnchor)
            val expected = when (val outcome = case.getString("expected")) {
                "paid" -> Resolution.Paid
                "not_charged" -> Resolution.NotCharged
                "not_paid" -> Resolution.NotPaid
                "timed_out" -> Resolution.TimedOut
                "unknown" -> Resolution.Unknown
                else -> error("unknown expected $outcome")
            }
            "${case.getString("id")}: expected $expected, got $actual".takeIf { actual != expected }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun `end-of-hold checks decide as the fixture says`() {
        val failures = cases("end_of_hold").mapNotNull { case ->
            val feed = case.getJSONArray("feed").let { items ->
                (0 until items.length()).map { items.getJSONObject(it) }.map { item ->
                    FeedItem(
                        kind = when (item.getString("type")) {
                            "received_crypto" -> FeedKind.ReceivedCrypto
                            "deposited_crypto" -> FeedKind.DepositedCrypto
                            "bought_crypto" -> FeedKind.BoughtCrypto
                            else -> FeedKind.Other
                        },
                        state = when (item.getString("state")) {
                            "COMPLETED" -> FeedState.Completed
                            "PENDING" -> FeedState.Pending
                            else -> FeedState.Unknown
                        },
                        timestampSeconds = item.getLong("ts"),
                        afterCursor = item.optBoolean("after_cursor", false),
                    )
                }
            }
            val actual = AccessKeyFunding.endOfHold(
                holdStartSeconds = case.getLong("hold_start_ts"),
                cursorKnown = case.getBoolean("cursor_known"),
                feed = feed.takeIf { case.getBoolean("feed_fetch_ok") },
                balances = holdings(case.getJSONArray("balances"))
                    .takeIf { case.getBoolean("balance_fetch_ok") },
                paid = case.getString("hold_outcome") == "paid",
                topUpMint = case.getString("top_up_mint"),
                dustFloorQuarks = case.getString("dust_floor_quarks").toULong(),
            )
            val expected = when (val outcome = case.getString("expected")) {
                "eligible" -> Check.Eligible
                "not_eligible" -> Check.NotEligible
                "owed" -> Check.Owed
                else -> error("unknown expected $outcome")
            }
            "${case.getString("id")}: expected $expected, got $actual".takeIf { actual != expected }
        }
        assertEquals(emptyList(), failures)
    }

    private fun cases(section: String): List<JSONObject> =
        fixture.getJSONArray(section).let { array -> (0 until array.length()).map { array.getJSONObject(it) } }

    /** Raw quarks are decimal strings so a u64 survives JSON. */
    private fun quarks(holdings: JSONArray): List<ULong> = holdings(holdings).map { it.quarks }

    private fun holdings(holdings: JSONArray): List<AccessKeyFunding.Holding> =
        (0 until holdings.length()).map {
            val holding = holdings.getJSONObject(it)
            AccessKeyFunding.Holding(holding.getString("mint"), holding.getString("quarks").toULong())
        }
}
