package com.flipcash.app.featureflags

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A release build has no "Force Onramp Off" flag: the onramp follows the server alone. */
@Suppress("UnusedReceiverParameter")
fun FeatureFlagController.observeForceOnrampOff(): StateFlow<Boolean> = ForcedOff

private val ForcedOff: StateFlow<Boolean> = MutableStateFlow(false)

internal fun variantFlagTitle(flag: FeatureFlag<*>): String = flag.key

internal fun variantFlagMessage(flag: FeatureFlag<*>): String = ""
