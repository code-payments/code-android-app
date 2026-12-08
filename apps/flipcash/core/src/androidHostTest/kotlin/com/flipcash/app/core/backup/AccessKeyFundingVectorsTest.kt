package com.flipcash.app.core.backup

import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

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
        assertEquals(constants.getString("usdf_min_quarks").toULong(), AccessKeyFunding.UsdfMinQuarks)
    }

    @Test
    fun `holdings are funded at the minimum`() {
        val failures = cases("holdings").mapNotNull { case ->
            val actual = AccessKeyFunding.isFunded(holdings(case.getJSONArray("holdings")), usdf)
            val expected = case.getBoolean("expected_funded")
            "${case.getString("id")}: expected $expected, got $actual".takeIf { actual != expected }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun `the prompt presents as the fixture says`() {
        val failures = cases("presentation").mapNotNull { case ->
            val actual = AccessKeyFunding.shouldPresent(
                AccessKeyFunding.Presentation(
                    backedUp = case.getBoolean("backed_up"),
                    firstLoadDone = case.getBoolean("first_load_done"),
                    atPresentationPoint = case.getBoolean("at_presentation_point"),
                    paymentInFlight = case.getBoolean("payment_in_flight"),
                    pendingTopUpRecord = case.getBoolean("pending_top_up_record"),
                    balanceRefreshOwed = case.getBoolean("balance_refresh_owed"),
                    holdings = holdings(case.getJSONArray("holdings")),
                ),
                usdf,
            )
            val expected = case.getBoolean("expected_present")
            "${case.getString("id")}: expected $expected, got $actual".takeIf { actual != expected }
        }
        assertEquals(emptyList(), failures)
    }

    private val usdf = Mint.usdf.base58()

    private fun cases(section: String): List<JSONObject> =
        fixture.getJSONArray(section).let { array -> (0 until array.length()).map { array.getJSONObject(it) } }

    /** Raw quarks are decimal strings so a u64 survives JSON; the fixture's "usdf" is the Dollars mint. */
    private fun holdings(holdings: JSONArray): List<AccessKeyFunding.Holding> =
        (0 until holdings.length()).map {
            val holding = holdings.getJSONObject(it)
            val mint = holding.getString("mint").let { name -> if (name == "usdf") usdf else name }
            AccessKeyFunding.Holding(mint, holding.getString("quarks").toULong())
        }
}
