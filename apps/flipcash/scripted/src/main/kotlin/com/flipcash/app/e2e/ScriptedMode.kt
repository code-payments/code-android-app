package com.flipcash.app.e2e

import android.content.Context
import android.os.Process
import android.util.Log
import com.flipcash.app.auth.internal.accounts.AccountStore
import com.flipcash.app.auth.internal.accounts.AccountStoreOverride
import com.flipcash.app.auth.internal.accounts.processMemoryAccountStore
import com.flipcash.app.e2e.payment.PaymentLedger
import com.flipcash.app.e2e.payment.releasePayment
import com.getcode.opencode.inject.ChannelKind
import com.getcode.opencode.inject.ManagedChannelOverride
import com.getcode.opencode.utils.network.defaultClientInterceptors
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import io.grpc.ManagedChannel
import java.io.File
import javax.inject.Provider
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

    private val process = ScriptedProcessState()
    private val arming: ScriptedArming? get() = process.arming
    private var server: ScriptedServer? = null
    private var manualLaunch = false

    /** Where the call log is copied when the app is about to stop, set by the runner. */
    @Volatile
    var exportDir: File? = null

    /** Arms [spec] (`<id>` or `<id>:record`). Throws [ScriptedViolation] when it cannot. */
    @Synchronized
    fun arm(context: Context, spec: String) {
        val assets = context.assets
        process.arm(spec) {
            ScriptedArming(
                readAsset = { path -> assets.open(path).bufferedReader().use { it.readText() } },
                logFile = File(context.cacheDir, "e2e/${ScriptedCallLog.EXPORT_NAME}"),
            )
        }
    }

    /** The armed scenario's id, or null when this launch is not scripted. */
    val armedScenarioId: String? get() = arming?.armed?.scenario?.id

    val isArmed: Boolean get() = arming?.armed != null

    @Synchronized
    internal fun prepareSession(context: Context) {
        prepareSession(context.dataDir, isArmed) { spec ->
            arm(context, spec)
            manualLaunch = true
        }
    }

    /** The UI test calls this only after both lines of the Paying page are visible. */
    fun releasePayment() = checkNotNull(arming?.armed).responder.releasePayment()

    /** Dispatches the user's retry [click] through [dispatch], opening the responder's gate inside it. */
    fun retryTap(dispatch: (() -> Unit) -> Unit, click: () -> Boolean) {
        val responder = arming?.armed?.responder ?: error("scripted mode is not armed")
        responder.retryTap(dispatch, click)
    }

    /** How many calls to [method] the log holds so far, whatever their outcome. */
    fun loggedCalls(method: String): Int =
        arming?.armed?.log?.lines().orEmpty().count { it.startsWith("$method ") }

    /** A plain launch built a real channel; arming after this fails closed. */
    internal fun noteRealChannel() = process.noteRealChannel()

    @Synchronized
    internal fun channel(features: Provider<Set<ScriptedFeature>>): ManagedChannel? {
        val armed = arming?.armed ?: return null
        val running = server ?: run {
            try {
                val responder = armed.resolve(features.get())
                if (manualLaunch) responder.withState {
                    (featureState as? PaymentLedger)?.let { it.releaseAfterMs = it.payingDwellMs }
                }
            } catch (_: Exception) {
                // Never return null here. That would select a real channel.
                stop("scripted feature registration failed")
                error("scripted process did not terminate")
            }
            ScriptedServer(armed, manualLaunch) { reason -> stop(reason) }.also { server = it }
        }
        return running.channelBuilder().intercept(defaultClientInterceptors()).build()
    }

    /** Copies the call log to the harness's output directory, if one was given. */
    fun exportLog() {
        val dir = exportDir ?: return
        runCatching { arming?.armed?.log?.export(dir) }
            .onFailure { Log.w(TAG, "could not export the call log: ${it.message}") }
    }

    /**
     * Stops the app on a violation, after the log is out. The process is ended directly, not by
     * throwing: the app's uncaught-exception handler rethrows in debug builds and the runtime may
     * ignore a throw on a worker thread, so a crash cannot be relied on to end the run. Neither
     * recording nor exporting the violation can stop it from ending: both are best effort, and
     * the process ends in a `finally`. The app is not restarted and nothing else runs after it.
     */
    internal fun stop(reason: String) = stopRun(
        reason = reason,
        record = { arming?.armed?.log?.append("scripted.session/Stop", "violation") },
        export = ::exportLog,
        terminate = ::terminateProcess,
    )

    /** Ends this process now: SIGKILL, then a hard halt in case the kill returns. */
    private fun terminateProcess() = endProcess(
        kill = { Process.killProcess(Process.myPid()) },
        halt = { Runtime.getRuntime().halt(it) },
    )
}

/**
 * Records a violation, exports the log, then ends the process. [record] and [export] are best
 * effort: whatever they throw, [terminate] still runs, exactly once, and nothing after it does.
 */
internal fun stopRun(reason: String, record: () -> Unit, export: () -> Unit, terminate: () -> Unit) {
    try {
        runCatching { Log.e("ScriptedMode", "scripted violation: $reason") }
        runCatching(record)
        runCatching(export)
    } finally {
        terminate()
    }
}

/** Ends the process with [kill], and with [halt] if [kill] returns or throws. Never runs shutdown hooks. */
internal fun endProcess(kill: () -> Unit, halt: (Int) -> Unit) {
    runCatching(kill)
    halt(STOPPED_EXIT_CODE)
}

private const val STOPPED_EXIT_CODE = 3

/** The debug [ManagedChannelOverride]: in-process channels while armed, the real ones otherwise. */
internal class ScriptedChannelOverride(
    private val features: Provider<Set<@JvmSuppressWildcards ScriptedFeature>>,
) : ManagedChannelOverride {
    override fun channel(kind: ChannelKind): ManagedChannel? = ScriptedMode.channel(features)

    override fun realChannelBuilt(kind: ChannelKind) = ScriptedMode.noteRealChannel()
}

/**
 * The debug [AccountStoreOverride]: an account list that lives in this process while armed, so a
 * scripted run's throwaway account is never written to Block Store or the system account. Unarmed,
 * it answers null and the app builds its usual store.
 */
internal object ScriptedAccountStoreOverride : AccountStoreOverride {
    override fun store(): AccountStore? =
        if (ScriptedMode.isArmed) processMemoryAccountStore() else null
}

@Module
@InstallIn(SingletonComponent::class)
internal object ScriptedModeModule {
    @Provides
    @Singleton
    fun provideChannelOverride(
        features: Provider<Set<@JvmSuppressWildcards ScriptedFeature>>,
    ): ManagedChannelOverride = ScriptedChannelOverride(features)

    @Provides
    @Singleton
    fun provideAccountStoreOverride(): AccountStoreOverride = ScriptedAccountStoreOverride
}

@Module
@InstallIn(SingletonComponent::class)
internal interface ScriptedFeaturesModule {
    @Multibinds
    fun features(): Set<ScriptedFeature>
}
