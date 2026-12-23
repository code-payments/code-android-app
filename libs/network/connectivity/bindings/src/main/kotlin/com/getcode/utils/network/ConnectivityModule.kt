package com.getcode.utils.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.TelephonyManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ConnectivityModule {

    @Provides
    fun providesWifiManager(
        @ApplicationContext context: Context,
    ): WifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    @Provides
    fun providesConnectivityManager(
        @ApplicationContext context: Context,
    ): ConnectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Provides
    fun providesTelephonyManager(
        @ApplicationContext context: Context,
    ): TelephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager

    @Provides
    @SuppressLint("NewApi")
    @Singleton
    fun providesNetworkObserver(
        connectivityManager: ConnectivityManager,
        telephonyManager: TelephonyManager,
        wifiManager: WifiManager,
        observerOverride: Optional<NetworkObserverOverride> = Optional.empty(),
    ): NetworkConnectivityListener {
        val observer = when (Build.VERSION.SDK_INT) {
            in Build.VERSION_CODES.N..Build.VERSION_CODES.P -> {
                Api24NetworkObserver(
                    wifiManager,
                    connectivityManager,
                    telephonyManager
                )
            }

            else -> Api29NetworkObserver(
                connectivityManager,
                telephonyManager
            )
        }
        return observerOverride.orElse(null)?.observer(observer) ?: observer
    }
}
