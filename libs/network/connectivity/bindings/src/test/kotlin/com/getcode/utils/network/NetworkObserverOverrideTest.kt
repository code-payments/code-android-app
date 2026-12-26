package com.getcode.utils.network

import android.net.ConnectivityManager
import io.mockk.every
import io.mockk.mockk
import java.util.Optional
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkObserverOverrideTest {
    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun connectivity(online: Boolean) = mockk<ConnectivityManager>(relaxed = true) {
        every { activeNetwork } returns if (online) mockk() else null
    }

    @Test
    fun `with nothing bound the app gets the device's own observer`() {
        for (online in listOf(true, false)) {
            // A caller outside the graph leaves the argument out. The graph passes an empty one.
            val outside = ConnectivityModule.providesNetworkObserver(connectivity(online), mockk(), mockk())
            val release = ConnectivityModule.providesNetworkObserver(connectivity(online), mockk(), mockk(), Optional.empty())
            for (observer in listOf(outside, release)) {
                assertIs<Api29NetworkObserver>(observer)
                assertEquals(online, observer.isConnected)
                assertEquals(online, observer.state.value.connected)
            }
        }
    }

    @Test
    fun `a bound override is given the device's observer and its answer is used`() {
        lateinit var device: NetworkConnectivityListener
        val stub = NetworkObserverStub()
        val replacing = object : NetworkObserverOverride {
            override fun observer(real: NetworkConnectivityListener) = stub.also { device = real }
        }
        assertSame(stub, ConnectivityModule.providesNetworkObserver(connectivity(false), mockk(), mockk(), Optional.of(replacing)))
        assertIs<Api29NetworkObserver>(device)

        val keeping = object : NetworkObserverOverride {
            override fun observer(real: NetworkConnectivityListener) = real.also { device = it }
        }
        assertSame(ConnectivityModule.providesNetworkObserver(connectivity(false), mockk(), mockk(), Optional.of(keeping)), device)
    }
}
