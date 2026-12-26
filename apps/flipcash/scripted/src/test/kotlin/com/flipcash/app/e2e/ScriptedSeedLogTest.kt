package com.flipcash.app.e2e

import kotlin.test.Test
import kotlin.test.assertEquals

/** Synthetic log lines only: no capture from a device, and no value that is a real account. */
class ScriptedSeedLogTest {
    private val pub = "C5hUUPNfyui9sr2EXzVgiZa733W1TRbUdvJcZLMFXdtw"
    private val other = "D6hzjNZD6oTXqScb9PdR3BhCveWez1oGNq8WA1DyxbXy"
    private val seeds = setOf(pub)

    private fun block(seed: String, tail: String = "sellFeeBps=101") =
        "LaunchpadMetadata { authority=A, mintVault=M, seed=$seed, $tail, supplyFromBonding=5 }"

    private fun response(body: String) =
        "12-23 17:52:11.831 1 2 I [RpcLogging] : Response: [GetMintsResponse { metadataByAddress={\"k\" -> Mint { $body } } }]"

    private fun hits(log: String, publicSeeds: Set<String> = seeds) = ScriptedSeedLog.unredactedSeedHits(log, publicSeeds)

    @Test
    fun `a seeded launchpad address in a GetMints response is let through`() =
        assertEquals(0, hits(response(block(pub))))

    @Test
    fun `one response with two seeded launchpads is let through`() =
        assertEquals(0, hits(response(block(pub) + ", " + block(pub))))

    @Test
    fun `redacted and null seeds still pass`() {
        assertEquals(0, hits("Login(seed=<redacted>, x=1)\nLogin(seed=null)"))
    }

    @Test
    fun `the same suffix outside a launchpad block counts`() =
        assertEquals(1, hits(response("route { seed=$pub, sellFeeBps=101 }")))

    @Test
    fun `a launchpad shape outside an rpc response line counts`() =
        assertEquals(1, hits("12-23 1 2 D App : ${block(pub)}"))

    @Test
    fun `a request line counts`() =
        assertEquals(1, hits("[RpcLogging] : Request: [GetMintsRequest { ${block(pub)} }]"))

    @Test
    fun `an address the scenario did not seed counts`() =
        assertEquals(1, hits(response(block(other))))

    @Test
    fun `a second seed in the same block counts`() =
        assertEquals(1, hits(response("LaunchpadMetadata { seed=$pub, seed=$pub, sellFeeBps=1 }")))

    @Test
    fun `a second seed occurrence on the same line counts`() =
        assertEquals(1, hits(response(block(pub)) + " Login(seed=$pub, fromDeeplink=false)"))

    @Test
    fun `a seed inside a nested route on the same line counts once and a seeded block none`() {
        val line = response(block(pub) + ", other { seed=abc }")
        assertEquals(1, hits(line))
    }

    @Test
    fun `no seeded addresses exempts nothing, as in a non-withdrawal run`() =
        assertEquals(1, hits(response(block(pub)), emptySet()))

    @Test
    fun `a seed with a longer value than the address does not match the address`() =
        assertEquals(1, hits(response(block(pub + "x"))))

    @Test
    fun `an unrelated log has no hits`() = assertEquals(0, hits("nothing here\nseedless line"))
}
