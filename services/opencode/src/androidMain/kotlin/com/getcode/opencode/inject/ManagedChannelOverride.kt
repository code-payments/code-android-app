package com.getcode.opencode.inject

import android.content.Context
import dagger.Module
import dagger.BindsOptionalOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.grpc.ManagedChannel
import java.util.Optional

/** Which of the four app channels a provider is building. */
enum class ChannelKind {
    Flipcash,
    FlipcashStreaming,
    OpenCode,
    OpenCodeStreaming,
}

/**
 * An optional hook that lets a build swap the channels the four providers hand out.
 *
 * Nothing binds it in a release build, so the providers always build their usual channel there.
 */
interface ManagedChannelOverride {
    /** The channel to hand out for [kind], or null when the provider should build its own. */
    fun channel(kind: ChannelKind): ManagedChannel?

    /** Called after a provider built its own channel for [kind]. */
    fun realChannelBuilt(kind: ChannelKind)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ManagedChannelOverrideModule {
    @BindsOptionalOf
    abstract fun managedChannelOverride(): ManagedChannelOverride
}

/** Hands the bound override to code that builds a channel outside the Hilt graph. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ManagedChannelOverrideEntryPoint {
    fun managedChannelOverride(): Optional<ManagedChannelOverride>
}

/**
 * The override this app bound, if any. A caller that invokes a channel provider directly passes
 * this, so it cannot build a real channel where the Hilt graph would hand out a swapped one.
 */
fun managedChannelOverrideOf(context: Context): Optional<ManagedChannelOverride> =
    EntryPointAccessors
        .fromApplication(context.applicationContext, ManagedChannelOverrideEntryPoint::class.java)
        .managedChannelOverride()

/** Returns the override's channel for [kind] when it has one, otherwise the channel [build] makes. */
fun Optional<ManagedChannelOverride>.channelOrBuild(
    kind: ChannelKind,
    build: () -> ManagedChannel,
): ManagedChannel {
    val hook = orElse(null) ?: return build()
    hook.channel(kind)?.let { return it }
    return build().also { hook.realChannelBuilt(kind) }
}
