package com.flipcash.app.notifications

import com.flipcash.services.models.ProfileBatch
import com.flipcash.services.models.Substitution
import com.flipcash.services.models.UserProfile
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SubstitutionUserNamesTest {

    private val alice: ID = listOf(1)
    private val bob: ID = listOf(2)
    private val carol: ID = listOf(3)
    private val dave: ID = listOf(4)

    private fun user(id: ID) = Substitution.UserId(fallback = "Someone", userId = id)

    private fun profile(id: ID, name: String) = UserProfile(
        displayName = name,
        socialAccounts = emptyList(),
        phoneNumber = null,
        email = null,
        userId = id,
    )

    @Test
    fun `uncached users across the title and body share one fetch, each id once`() = runTest {
        val calls = mutableListOf<List<ID>>()

        val names = resolveSubstitutionUserNames(
            substitutions = listOf(
                user(alice),
                Substitution.Phone(fallback = "+1…", phoneNumber = "+15555550100"),
                user(bob),
                user(alice),
                user(carol),
            ),
            cachedName = { if (it == carol) "Carol" else null },
            fetch = { ids ->
                calls += ids
                ProfileBatch(
                    found = mapOf(alice to profile(alice, "Alice"), bob to profile(bob, "Bob")),
                    missing = emptyList(),
                    failed = emptyList(),
                )
            },
        )

        assertEquals(listOf(listOf(alice, bob)), calls)
        assertEquals(mapOf(alice to "Alice", bob to "Bob", carol to "Carol"), names)
    }

    @Test
    fun `missing, failed and blank-named users are left out so their fallback renders`() = runTest {
        val names = resolveSubstitutionUserNames(
            substitutions = listOf(user(alice), user(bob), user(carol), user(dave)),
            cachedName = { null },
            fetch = {
                ProfileBatch(
                    found = mapOf(alice to profile(alice, "Alice"), dave to profile(dave, "  ")),
                    missing = listOf(bob),
                    failed = listOf(carol),
                )
            },
        )

        assertEquals(mapOf(alice to "Alice"), names)
    }

    @Test
    fun `no fetch when every user is cached or there are no user substitutions`() = runTest {
        var fetches = 0
        val fetch: suspend (List<ID>) -> ProfileBatch = { fetches++; ProfileBatch.Empty }

        val cached = resolveSubstitutionUserNames(
            substitutions = listOf(user(alice), user(alice)),
            cachedName = { "Alice" },
            fetch = fetch,
        )
        val phoneOnly = resolveSubstitutionUserNames(
            substitutions = listOf(Substitution.Phone(fallback = "+1…", phoneNumber = "+15555550100")),
            cachedName = { error("no user substitutions to look up") },
            fetch = fetch,
        )

        assertEquals(mapOf(alice to "Alice"), cached)
        assertTrue(phoneOnly.isEmpty())
        assertEquals(0, fetches)
    }
}
