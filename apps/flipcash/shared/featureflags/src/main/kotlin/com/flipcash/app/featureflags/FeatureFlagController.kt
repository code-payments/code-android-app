package com.flipcash.app.featureflags

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

interface FeatureFlagController {
    fun enableBetaFeatures()
    fun disableBetaFeatures()
    fun observeOverride(): StateFlow<Boolean>

    /**
     * The stored beta override, read once. [observeOverride] holds false until the store loads, so
     * a caller that needs the stored value before then (the launch choosing its shell) reads this.
     */
    suspend fun getOverride(): Boolean = observeOverride().value

    fun set(flag: FeatureFlag<*>, value: Boolean)
    suspend fun get(flag: FeatureFlag<*>): Boolean
    fun observe(): StateFlow<List<BetaFeature>>
    fun observe(flag: FeatureFlag<*>): StateFlow<Boolean>
    fun setOption(flag: FeatureFlag<*>, optionKey: String)
    fun getOption(flag: FeatureFlag<*>): StateFlow<String>
    fun reset(flag: FeatureFlag<*>)
    fun reset()

    /**
     * The option the retired Labs Appearance entry stored (`appearance_override_option`), or null
     * when there is none. Waits for a restored install's flag reset to finish first, so a value
     * restored from another device is never read, and throws if that reset failed. Only the
     * appearance migration calls it.
     */
    suspend fun readLegacyAppearanceOverride(): String?

    /** Removes the retired Labs Appearance option, if present. Only the appearance migration calls it. */
    suspend fun removeLegacyAppearanceOverride()
}

object NoOpFeatureFlagController : FeatureFlagController {
    override fun enableBetaFeatures() = Unit
    override fun disableBetaFeatures() = Unit
    override fun observeOverride(): StateFlow<Boolean> = MutableStateFlow(false)
    override fun set(flag: FeatureFlag<*>, value: Boolean) = Unit

    override suspend fun get(flag: FeatureFlag<*>): Boolean = false

    override fun observe(): StateFlow<List<BetaFeature>> =
        MutableStateFlow(FeatureFlag.entries.map { BetaFeature(it, it.defaultEnabled) })

    override fun observe(flag: FeatureFlag<*>): StateFlow<Boolean> = MutableStateFlow(false)

    override fun setOption(flag: FeatureFlag<*>, optionKey: String) = Unit
    override fun getOption(flag: FeatureFlag<*>): StateFlow<String> = MutableStateFlow(flag.defaultOption)

    override fun reset(flag: FeatureFlag<*>) = Unit
    override fun reset() = Unit
    override suspend fun readLegacyAppearanceOverride(): String? = null
    override suspend fun removeLegacyAppearanceOverride() = Unit
}

val LocalFeatureFlags = staticCompositionLocalOf<FeatureFlagController> { NoOpFeatureFlagController }
