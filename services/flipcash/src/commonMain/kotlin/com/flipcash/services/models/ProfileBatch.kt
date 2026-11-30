package com.flipcash.services.models

import com.getcode.opencode.model.core.ID

/**
 * What one [com.flipcash.services.controllers.ProfileController.getProfilesForUsers] call learned
 * about the users it was asked for. Each requested id lands in exactly one of the three.
 */
data class ProfileBatch(
    /**
     * Partial profiles keyed by the id the caller asked for. Only the display name, username,
     * profile picture, join time and flipcard color are set; see
     * [com.flipcash.services.repository.ProfileRepository.getProfiles].
     */
    val found: Map<ID, UserProfile>,
    /** Ids an OK response left out: the server has no profile for them that this viewer can see. */
    val missing: List<ID>,
    /** Ids whose request failed, so nothing is known about them. */
    val failed: List<ID>,
) {
    companion object {
        val Empty = ProfileBatch(found = emptyMap(), missing = emptyList(), failed = emptyList())
    }
}
