package com.flipcash.app.e2e

import android.content.Context
import android.os.Process
import android.util.Log
import com.flipcash.app.auth.internal.accounts.AccountStore
import com.flipcash.app.auth.internal.accounts.AccountStoreOverride
import com.flipcash.app.auth.internal.accounts.processMemoryAccountStore
import com.flipcash.app.e2e.payment.releasePayment
import com.getcode.opencode.inject.ChannelKind
import com.getcode.opencode.inject.ManagedChannelOverride
import com.getcode.utils.network.NetworkConnectivityListener
import com.flipcash.shared.payments.withdrawal.WithdrawalSettlementTrustOverride
import com.getcode.utils.network.NetworkObserverOverride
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

    internal val process = ScriptedProcessState()
    private val arming: ScriptedArming? get() = process.arming

    /** Where the call log is copied when the app is about to stop, set by the runner. */
    @Volatile
    var exportDir: File? = null

    /** Arms [spec] (`<id>` or `<id>:record`). Throws [ScriptedViolation] when it cannot. */
    @Synchronized
    fun arm(context: Context, spec: String) {
        process.arm(spec) { newArming(context) }
    }

    private fun newArming(context: Context): ScriptedArming {
        val assets = context.assets
        return ScriptedArming(
            readAsset = { path -> assets.open(path).bufferedReader().use { it.readText() } },
            logFile = logFile(context),
        )
    }

    private fun logFile(context: Context) = File(context.cacheDir, "e2e/${ScriptedCallLog.EXPORT_NAME}")

    /**
     * The runner's first step, before it can read its arguments: continues the run a restart
     * ticket names, or arms [defaultSpec]. [confirmRun] then checks the arguments.
     */
    @Synchronized
    fun beginRun(context: Context, defaultSpec: String) {
        val ticket = RestartTicket.take(context.dataDir, logFile(context), processIdentity())
        if (ticket == null) arm(context, defaultSpec) else process.resume(ticket) { newArming(context) }
    }

    /**
     * Applies the runner's `e2e_scenario`. A resumed process must be asked for the run it
     * continues. Anything else wipes the kept data and stops before `Application.onCreate`.
     */
    @Synchronized
    fun confirmRun(context: Context, spec: String?) {
        if (!isResumed) {
            if (spec != null) arm(context, spec)
            return
        }
        if (spec == armedScenarioId) return
        val problem = try {
            ScriptedSessionGuard.apply(context.dataDir, armed = true)
            "the restart is for another scenario"
        } catch (violation: ScriptedViolation) {
            violation.reason
        }
        stop("scripted.session: $problem")
    }

    /**
     * Ends this process's money calls and leaves the ticket that lets the next runner process
     * continue the run. Call it once the send is funded, as the last step before the process ends.
     */
    @Synchronized
    fun prepareRestart(context: Context) {
        val armed = arming?.armed ?: throw ScriptedViolation("not armed")
        if (armed.isRecording || process.manualLaunch) throw ScriptedViolation("only a strict run restarts")
        val snapshot = armed.responder.withState {
            val ledger = withdrawal ?: throw ScriptedViolation("${armed.scenario.id} is not a withdrawal")
            ledger.sealForRestart(owner)
        }
        RestartTicket(armed.scenario.id, processIdentity(), armed.log.lines().size, snapshot).write(context.dataDir)
    }

    /** True in the process that continues a run after its restart. */
    val isResumed: Boolean get() = arming?.armed?.isResumed == true

    private fun processIdentity() = "${Process.myPid()}@${Process.getStartElapsedRealtime()}"

    /** The armed scenario's id, or null when this launch is not scripted. */
    val armedScenarioId: String? get() = arming?.armed?.scenario?.id

    val isArmed: Boolean get() = arming?.armed != null

    /**
     * True only for an armed, strict, non-manual, non-recording withdrawal run whose in-process server is
     * running and whose channel is open. Read live, never cached: the strict withdrawal entry and its
     * settlement proof both depend on this and on nothing else.
     */
    val isServingWithdrawal: Boolean get() = process.isServingWithdrawal

    @Synchronized
    internal fun prepareSession(context: Context) {
        prepareSession(context.dataDir, isArmed, isResumed) { spec ->
            arm(context, spec)
            process.noteManualLaunch()
        }
    }

    /** The UI test calls this only after both lines of the Paying page are visible. */
    fun releasePayment() = checkNotNull(arming?.armed).responder.releasePayment()

    /**
     * The public launchpad seed addresses the armed withdrawal scenario seeded, as the app's RPC log prints
     * them (Base58). Empty when no withdrawal is armed, so a log check then exempts nothing.
     */
    fun launchpadSeedAddresses(): Set<String> {
        val armed = arming?.armed ?: return emptySet()
        return runCatching {
            armed.responder.withState { withdrawal?.seed?.tokens.orEmpty().map { ScriptedLogin.base58(it.seed.hexBytes()) }.toSet() }
        }.getOrDefault(emptySet())
    }

    /** Moves a withdrawal to its scenario's `release` answers and sends new prices to the app. */
    fun releaseWithdrawal() = checkNotNull(process.server) { "nothing is served yet" }.releaseWithdrawal()

    /** Dispatches the user's retry [click] through [dispatch], opening the responder's gate inside it. */
    fun retryTap(dispatch: (() -> Unit) -> Unit, click: () -> Boolean) {
        val responder = arming?.armed?.responder ?: error("scripted mode is not armed")
        responder.retryTap(dispatch, click)
    }

    /** How many calls to [method] the log holds so far, whatever their outcome. */
    fun loggedCalls(method: String): Int =
        arming?.armed?.log?.lines().orEmpty().count { it.startsWith("$method ") }

    /** Every swap and intent call in the log so far, under its wire method or an alias. */
    fun loggedMoneyCalls(): List<String> = arming?.armed?.log?.moneyCalls().orEmpty()

    /** A plain launch built a real channel; arming after this fails closed. */
    internal fun noteRealChannel() = process.noteRealChannel()

    @Synchronized
    internal fun channel(features: Provider<Set<ScriptedFeature>>): ManagedChannel? = process.channel(features, ::stop)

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

/** The debug [NetworkObserverOverride]: see [ScriptedNetworkObserver]. Unarmed, it changes nothing. */
internal class ScriptedNetworkObserverOverride(private val process: ScriptedProcessState) : NetworkObserverOverride {
    override fun observer(real: NetworkConnectivityListener) = process.networkObserver(real)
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

    @Provides
    @Singleton
    fun provideNetworkObserverOverride(): NetworkObserverOverride =
        ScriptedNetworkObserverOverride(ScriptedMode.process)

    /**
     * Vouches for the in-process server, and only while a strict withdrawal run is being served: the
     * predicate is read at each ask, so it ends with the run. Nothing else in a debug build is trusted.
     */
    @Provides
    @Singleton
    fun provideWithdrawalSettlementTrustOverride(): WithdrawalSettlementTrustOverride =
        WithdrawalSettlementTrustOverride { ScriptedMode.isServingWithdrawal }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface ScriptedFeaturesModule {
    @Multibinds
    fun features(): Set<ScriptedFeature>
}
