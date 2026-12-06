package com.flipcash.app.featureflags

import com.flipcash.app.ksp.annotations.FeatureFlagMarker
import kotlinx.coroutines.flow.StateFlow

/**
 * Never offers the Coinbase (Google Pay) onramp, even when the server does, so the USDC deposit
 * paths show.
 *
 * Lives in the debug source set: a release build has no such flag, no stored key and no Labs row,
 * and [observeForceOnrampOff] there is always off.
 */
@FeatureFlagMarker
data object ForceOnrampOff : FeatureFlag<Boolean> {
    override val key: String = "force_onramp_off_enabled"
    override val default: Boolean = false
    override val launched: Boolean = false
    override val visible: Boolean = true
    override val persistLogOut: Boolean = false
}

/** Whether the debug-only "Force Onramp Off" flag is on. */
fun FeatureFlagController.observeForceOnrampOff(): StateFlow<Boolean> = observe(ForceOnrampOff)

internal fun variantFlagTitle(flag: FeatureFlag<*>): String = when (flag) {
    ForceOnrampOff -> "Force Onramp Off"
    else -> flag.key
}

internal fun variantFlagMessage(flag: FeatureFlag<*>): String = when (flag) {
    ForceOnrampOff ->
        "If enabled, Google Pay through Coinbase is never offered, even when the server allows it, so the USDC deposit paths show."
    else -> ""
}
