package com.getcode.utils.network

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * An optional hook that lets a build wrap the app's network observer.
 *
 * Nothing binds it in a release build, so the app always gets the device's own observer there.
 */
interface NetworkObserverOverride {
    /** The observer to hand out in place of [real], which may be [real] itself. */
    fun observer(real: NetworkConnectivityListener): NetworkConnectivityListener
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NetworkObserverOverrideModule {
    @BindsOptionalOf
    abstract fun networkObserverOverride(): NetworkObserverOverride
}
