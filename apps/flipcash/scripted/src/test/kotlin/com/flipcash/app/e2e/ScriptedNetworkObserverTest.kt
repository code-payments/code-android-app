package com.flipcash.app.e2e

import android.net.ConnectivityManager
import com.flipcash.app.e2e.withdraw.RESTART_SCENARIOS
import com.flipcash.app.e2e.withdraw.WITHDRAW_SCENARIOS
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.getcode.utils.network.ConnectionType
import com.getcode.utils.network.ConnectivityModule
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkObserverOverride
import com.getcode.utils.network.NetworkState
import com.getcode.utils.network.SignalStrength
import io.grpc.CallOptions
import io.grpc.ManagedChannel
import io.grpc.MethodDescriptor
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.stub.ClientCalls
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.Optional
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout

/**
 * What the app is told about its connection in each kind of launch. A [Launch] is one process: it
 * arms as the runner does, and asks the app's own [ConnectivityModule] for the observer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScriptedNetworkObserverTest {
    private val dir = Files.createTempDirectory("network").toFile()
    private val launches = mutableListOf<Launch>()

    @BeforeTest
    fun setUp() {
        CurveTestInitializer.initialize()
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        launches.forEach { it.close() }
        Dispatchers.resetMain()
        dir.deleteRecursively()
    }

    private inner class Launch(spec: String? = null, online: Boolean = false) {
        val process = ScriptedProcessState()
        val stops = mutableListOf<String>()
        val channels = mutableListOf<ManagedChannel>()
        private val log = File(dir, "${launches.size}.log")
        private val connectivity = mockk<ConnectivityManager>(relaxed = true) {
            every { activeNetwork } returns if (online) mockk() else null
        }

        init {
            launches += this
            if (spec != null) arm(spec)
        }

        /** The device's own observer, as [ConnectivityModule] made it. */
        lateinit var device: NetworkConnectivityListener
            private set

        /** The observer the app's graph holds, built on first use as the graph builds it. */
        val observer: NetworkConnectivityListener by lazy {
            val debug = ScriptedNetworkObserverOverride(process)
            val noting = object : NetworkObserverOverride {
                override fun observer(real: NetworkConnectivityListener) = debug.observer(real.also { device = it })
            }
            ConnectivityModule.providesNetworkObserver(connectivity, mockk(), mockk(), Optional.of(noting))
        }

        /** Whether the app holds the device's observer itself, with nothing around it. */
        fun assertUntouched() = observer.let { assertSame(device, it) }

        fun newArming() = ScriptedArming({ File("src/main/assets", it).readText() }, log)

        fun arm(spec: String) = process.arm(spec, ::newArming)

        fun channel(
            features: Provider<Set<ScriptedFeature>> = Provider { featuresOf(process.arming?.armed?.scenario?.id) },
        ): ManagedChannel? = process.channel(features) { stops += it }?.also { channels += it }

        fun close() {
            channels.forEach { it.shutdownNow() }
            process.server?.shutdown()
        }
    }

    private fun featuresOf(id: String?): Set<ScriptedFeature> = when (id) {
        in WITHDRAW_SCENARIOS -> setOf(WithdrawFeature(id!!))
        "chat-send-retry" -> setOf(ChatSendRetryFeature())
        "request-pay" -> setOf(RequestPayFeature())
        else -> emptySet()
    }

    private fun assertServed(observer: NetworkConnectivityListener, message: String? = null) {
        assertTrue(observer.isConnected, message)
        assertEquals(ConnectionType.Wifi, observer.type, message)
        assertEquals(served, observer.state.value, message)
        assertEquals(listOf(served), observer.state.replayCache, message)
    }

    private fun assertOffline(observer: NetworkConnectivityListener, message: String? = null) {
        assertFalse(observer.isConnected, message)
        assertEquals(ConnectionType.Unknown, observer.type, message)
        assertEquals(NetworkState.Default, observer.state.value, message)
    }

    // Serving

    @Test
    fun `every strict withdrawal is connected from its first channel on`() {
        for (id in WITHDRAW_SCENARIOS) {
            val launch = Launch(id)
            // The graph may build the observer before any channel. Nothing is serving yet.
            assertOffline(launch.observer, id)
            assertNotNull(launch.channel(), id)
            assertServed(launch.observer, id)
            assertEquals(emptyList(), launch.stops, id)
        }
    }

    @Test
    fun `an observer built after the channel is connected at once`() {
        val launch = Launch("withdraw-dollars")
        launch.channel()
        assertServed(launch.observer)
    }

    @Test
    fun `the runner's scenario decides even when the observer was built under its default`() {
        val launch = Launch("chat-send-retry")
        val observer = launch.observer
        launch.arm("withdraw-dollars")
        assertOffline(observer)
        launch.channel()
        assertServed(observer)
    }

    @Test
    fun `the process that continues a restart is connected on its own channel`() {
        val id = RESTART_SCENARIOS.first()
        val log = File(dir, "restart.log")
        val run = WithdrawRun(id, log)
        val ticket = try {
            run.login()
            run.readEverything()
            run.steps.forEach { run.complete(it) }
            RestartTicket(id, "1@100", run.lines.size, run.responder.withState { withdrawal!!.sealForRestart(owner) })
        } finally {
            run.close()
        }
        val launch = Launch()
        launch.process.resume(ticket) { ScriptedArming({ File("src/main/assets", it).readText() }, log) }
        assertOffline(launch.observer)
        launch.channel()
        assertServed(launch.observer)
    }

    // Not serving

    @Test
    fun `an unarmed debug process keeps the device's own observer`() {
        for (online in listOf(true, false)) {
            val launch = Launch(online = online)
            launch.assertUntouched()
            assertNull(launch.channel())
            assertEquals(online, launch.observer.isConnected)
        }
        val real = FakeNetwork()
        assertSame(real, ScriptedModeModule.provideNetworkObserverOverride().observer(real))
    }

    @Test
    fun `an unknown scenario does not arm and keeps the device's own observer`() {
        val launch = Launch()
        assertFailsWith<ScriptedViolation> { launch.arm("withdraw-unknown") }
        launch.assertUntouched()
        assertNull(launch.channel())
        assertOffline(launch.observer)
    }

    @Test
    fun `record, manual and other scenarios read as the device even while served`() {
        for (spec in listOf("withdraw-dollars:record", "scripted-base", "chat-send-retry", "request-pay")) {
            val launch = Launch(spec)
            assertNotNull(launch.channel(), spec)
            assertTrue(launch.process.server!!.isRunning, spec)
            assertOffline(launch.observer, spec)
        }
        for (spec in listOf("withdraw-dollars", "withdraw-dollars:record")) {
            val launch = Launch(spec)
            launch.process.noteManualLaunch()
            assertNotNull(launch.channel(), spec)
            assertOffline(launch.observer, "manual $spec")
        }
    }

    @Test
    fun `a server that could not start leaves the device's state`() {
        val launch = Launch("withdraw-dollars")
        assertFailsWith<IllegalStateException> { launch.channel { error("no features") } }
        assertEquals(listOf("scripted feature registration failed"), launch.stops)
        assertNull(launch.process.server)
        assertOffline(launch.observer)
    }

    @Test
    fun `it reads as offline again once every channel is shut down`() {
        val launch = Launch("withdraw-dollars")
        val first = launch.channel()!!
        val second = launch.channel()!!
        first.shutdownNow()
        assertServed(launch.observer)
        second.shutdown()
        assertTrue(launch.process.server!!.isRunning)
        assertOffline(launch.observer)
        launch.channel()
        assertServed(launch.observer)
    }

    @Test
    fun `after the server stops it reads as offline and calls fail in process`() {
        val launch = Launch("withdraw-dollars")
        val channel = launch.channel()!!
        assertTrue(call(channel).isNotEmpty())
        launch.process.server!!.shutdown()
        assertFalse(channel.isShutdown)
        assertOffline(launch.observer)
        assertEquals(Status.Code.UNAVAILABLE, assertFailsWith<StatusRuntimeException> { call(channel) }.status.code)
        // A later channel is still this process's in-process one, never null, which would select a real one.
        assertNotNull(launch.channel())
        assertOffline(launch.observer)
    }

    @Test
    fun `one launch does not carry over to the next`() {
        val serving = Launch("withdraw-dollars")
        serving.channel()
        assertServed(serving.observer)

        val plain = Launch()
        plain.assertUntouched()
        assertOffline(plain.observer)
        val other = Launch("chat-send-retry").apply { channel() }
        assertOffline(other.observer)
        val next = Launch("withdraw-dollars")
        assertOffline(next.observer)

        next.channel()
        serving.process.server!!.shutdown()
        assertOffline(serving.observer)
        assertServed(next.observer)
    }

    // Collecting

    @Test
    fun `a collector follows the channel, the server and the device`() = runBlocking {
        val launch = Launch("withdraw-dollars")
        val real = FakeNetwork()
        val observer = ScriptedNetworkObserverOverride(launch.process).observer(real)
        assertSame(observer.state, observer.state)
        val seen = Channel<NetworkState>(Channel.UNLIMITED)
        val collecting = launch(Dispatchers.Default) { observer.state.collect { seen.send(it) } }
        suspend fun next() = withTimeout(5_000) { seen.receive() }

        assertEquals(NetworkState.Default, next())
        val channel = launch.channel()!!
        assertEquals(served, next())
        channel.shutdownNow()
        assertEquals(NetworkState.Default, next())
        launch.channel()
        assertEquals(served, next())

        // A connected device is reported as it is, and losing that connection is not an outage here.
        real.state.value = cellular
        assertEquals(cellular, next())
        assertEquals(ConnectionType.Cellular, observer.type)
        real.state.value = NetworkState.Default
        assertEquals(served, next())

        launch.process.server!!.shutdown()
        assertEquals(NetworkState.Default, next())

        withTimeout(5_000) { real.state.subscriptionCount.first { it == 1 } }
        collecting.cancel()
        collecting.join()
        withTimeout(5_000) { real.state.subscriptionCount.first { it == 0 } }
        assertTrue(seen.tryReceive().isFailure)
    }

    @Test
    fun `a collector that starts late or restarts sees only the current state`() = runBlocking {
        val launch = Launch("withdraw-dollars")
        val observer = ScriptedNetworkObserverOverride(launch.process).observer(FakeNetwork())
        launch.channel()
        assertEquals(served, withTimeout(5_000) { observer.state.first() })
        launch.process.server!!.shutdown()
        assertEquals(NetworkState.Default, withTimeout(5_000) { observer.state.first() })
    }

    private class FakeNetwork : NetworkConnectivityListener {
        override val state = MutableStateFlow(NetworkState.Default)
        override val isConnected get() = state.value.connected
        override val type get() = state.value.type
    }

    private fun call(channel: ManagedChannel): ByteArray = ClientCalls.blockingUnaryCall(
        channel, userFlags, CallOptions.DEFAULT.withDeadlineAfter(5, TimeUnit.SECONDS), ByteArray(0),
    )

    private companion object {
        val served = NetworkState(connected = true, signalStrength = SignalStrength.Strong, type = ConnectionType.Wifi)
        val cellular = NetworkState(connected = true, signalStrength = SignalStrength.Poor, type = ConnectionType.Cellular)

        val bytes = object : MethodDescriptor.Marshaller<ByteArray> {
            override fun stream(value: ByteArray): InputStream = value.inputStream()
            override fun parse(stream: InputStream): ByteArray = stream.readBytes()
        }

        val userFlags: MethodDescriptor<ByteArray, ByteArray> = MethodDescriptor.newBuilder<ByteArray, ByteArray>()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName("flipcash.account.v1.Account/GetUserFlags")
            .setRequestMarshaller(bytes)
            .setResponseMarshaller(bytes)
            .build()
    }
}
