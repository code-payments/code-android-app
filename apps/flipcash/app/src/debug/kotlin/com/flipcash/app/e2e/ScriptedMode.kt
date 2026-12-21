package com.flipcash.app.e2e

import android.content.Context
import android.util.Log
import com.getcode.opencode.inject.ChannelKind
import com.getcode.opencode.inject.ManagedChannelOverride
import com.getcode.opencode.utils.network.defaultClientInterceptors
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.grpc.ManagedChannel
import java.io.File
import javax.inject.Singleton

/**
 * The process-wide scripted-UI-test state. Debug builds only: nothing here ships in release.
 *
 * The instrumentation runner arms it before `Application.onCreate` ([arm]); a debug-only
 * lifecycle callback cross-checks the launch intent against it ([ScriptedSessionProvider]);
 * the Hilt override ([ScriptedChannelOverride]) hands the app in-process channels in place of
 * its four real ones. An unarmed debug build changes nothing.
 */
object ScriptedMode {
    private const val TAG = "ScriptedMode"

    private var arming: ScriptedArming? = null
    private var server: ScriptedServer? = null

    /** Where the call log is copied when the app is about to stop, set by the runner. */
    @Volatile
    var exportDir: File? = null

    /** Arms [spec] (`<id>` or `<id>:record`). Throws [ScriptedViolation] when it cannot. */
    @Synchronized
    fun arm(context: Context, spec: String) {
        val assets = context.assets
        val state = arming ?: ScriptedArming(
            readAsset = { path -> assets.open(path).bufferedReader().use { it.readText() } },
            logFile = File(context.cacheDir, "e2e/${ScriptedCallLog.EXPORT_NAME}"),
        ).also { arming = it }
        if (state.armed == null) state.arm(spec) else state.rearm(spec)
    }

    /** The armed scenario's id, or null when this launch is not scripted. */
    val armedScenarioId: String? get() = arming?.armed?.scenario?.id

    val isArmed: Boolean get() = arming?.armed != null

    @Synchronized
    internal fun arming(): ScriptedArming {
        return arming ?: error("scripted mode used before the runner set it up")
    }

    /** A plain launch built a real channel; arming after this fails closed. */
    @Synchronized
    internal fun noteRealChannel() {
        val state = arming
        if (state != null) state.noteRealChannel() else realChannelBeforeSetup = true
    }

    @Volatile
    private var realChannelBeforeSetup = false

    @Synchronized
    internal fun channel(kind: ChannelKind): ManagedChannel? {
        val armed = arming?.armed ?: return null
        val running = server ?: ScriptedServer(armed) { reason -> stop(reason) }.also { server = it }
        return running.channelBuilder().intercept(defaultClientInterceptors()).build()
    }

    /** Copies the call log to the harness's output directory, if one was given. */
    fun exportLog() {
        val dir = exportDir ?: return
        runCatching { arming?.armed?.log?.export(dir) }
            .onFailure { Log.w(TAG, "could not export the call log: ${it.message}") }
    }

    /**
     * Stops the app on a violation, after the log is out. The crash goes through a fresh thread
     * so it reaches the default handler whichever thread found the violation.
     */
    fun stop(reason: String) {
        Log.e(TAG, "scripted violation: $reason")
        arming?.armed?.log?.append("scripted.session/Stop", "violation")
        exportLog()
        Thread { throw ScriptedViolation(reason) }.apply { name = "scripted-stop" }.start()
    }
}

/** The debug [ManagedChannelOverride]: in-process channels while armed, the real ones otherwise. */
internal object ScriptedChannelOverride : ManagedChannelOverride {
    override fun channel(kind: ChannelKind): ManagedChannel? = ScriptedMode.channel(kind)

    override fun realChannelBuilt(kind: ChannelKind) = ScriptedMode.noteRealChannel()
}

@Module
@InstallIn(SingletonComponent::class)
internal object ScriptedModeModule {
    @Provides
    @Singleton
    fun provideChannelOverride(): ManagedChannelOverride = ScriptedChannelOverride
}
