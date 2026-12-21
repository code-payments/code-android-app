package com.getcode.opencode.inject

import dagger.Module
import dagger.BindsOptionalOf
import dagger.hilt.InstallIn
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

/** Returns the override's channel for [kind] when it has one, otherwise the channel [build] makes. */
fun Optional<ManagedChannelOverride>.channelOrBuild(
    kind: ChannelKind,
    build: () -> ManagedChannel,
): ManagedChannel {
    val hook = orElse(null) ?: return build()
    hook.channel(kind)?.let { return it }
    return build().also { hook.realChannelBuilt(kind) }
}
