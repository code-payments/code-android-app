package com.flipcash.app.notifications

import com.flipcash.services.models.ProfileBatch
import com.flipcash.services.models.Substitution
import com.getcode.opencode.model.core.ID

/**
 * Display names for every user a push's [substitutions] name, cache-first.
 *
 * The title and body can name the same user, so each id is looked up once. Ids with a cached
 * name are read from [cachedName]; the rest go to [fetch] together, as one `GetProfiles` call
 * rather than one profile call per placeholder.
 *
 * An id is left out when its name is blank, the server has no profile for it, or its request
 * failed, so the caller renders that substitution's fallback. Fetched profiles are not cached,
 * as before.
 */
internal suspend fun resolveSubstitutionUserNames(
    substitutions: List<Substitution>,
    cachedName: suspend (ID) -> String?,
    fetch: suspend (List<ID>) -> ProfileBatch,
): Map<ID, String> {
    val userIds = substitutions.filterIsInstance<Substitution.UserId>().map { it.userId }.distinct()
    if (userIds.isEmpty()) return emptyMap()

    val names = mutableMapOf<ID, String>()
    val uncached = mutableListOf<ID>()
    for (userId in userIds) {
        val cached = cachedName(userId)
        if (cached != null) names[userId] = cached else uncached += userId
    }
    if (uncached.isEmpty()) return names

    for ((userId, profile) in fetch(uncached).found) {
        profile.displayName.takeIf { it.isNotBlank() }?.let { names[userId] = it }
    }
    return names
}
