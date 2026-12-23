package com.flipcash.app.e2e

/**
 * The logcat check for a login seed that leaves one exemption: a launchpad's `seed`, the public
 * account address the app's RPC log prints in a `GetMints` response as
 * `LaunchpadMetadata { ..., seed=<address>, sellFeeBps=... }`.
 *
 * The exemption is as narrow as the log allows. It applies to one `seed` field per
 * `LaunchpadMetadata { }` block, on a `[RpcLogging]` response line, and only when the address is one
 * the scripted scenario itself seeded. Every other `seed=` still counts, including a second one on
 * the same line, an address the scenario did not seed, and the same text outside a launchpad block.
 */
object ScriptedSeedLog {
    private val UNREDACTED = Regex("seed=(?!<redacted>|null)")
    private val LAUNCHPAD_BLOCK = Regex("""LaunchpadMetadata \{ ([^{}]*) \}""")
    private val SEED_FIELD = Regex("""(^|, )seed=([^,]*)(?=,|$)""")

    /** What a vouched seed field is rewritten to: it contains no `seed=`, so it is not counted. */
    private const val VOUCHED = "scriptedLaunchpadAddress="

    /**
     * How many unredacted `seed=` occurrences [logcat] holds once each launchpad seed that is one of
     * [publicSeeds] has been set aside. Only a count leaves this function: a match could be the secret.
     */
    fun unredactedSeedHits(logcat: String, publicSeeds: Set<String>): Int {
        if (publicSeeds.isEmpty()) return UNREDACTED.findAll(logcat).count()
        val scoped = logcat.lineSequence().joinToString("\n") { line ->
            if ("[RpcLogging]" in line && "Response:" in line) vouch(line, publicSeeds) else line
        }
        return UNREDACTED.findAll(scoped).count()
    }

    private fun vouch(line: String, publicSeeds: Set<String>): String =
        LAUNCHPAD_BLOCK.replace(line) { block ->
            var vouched = false
            val fields = SEED_FIELD.replace(block.groupValues[1]) { field ->
                if (!vouched && field.groupValues[2] in publicSeeds) {
                    vouched = true
                    field.groupValues[1] + VOUCHED + field.groupValues[2]
                } else {
                    field.value
                }
            }
            "LaunchpadMetadata { $fields }"
        }
}
