package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.common.v1.Common
import com.flipcash.app.e2e.payment.SUBMIT_INTENT_PAYMENT
import com.flipcash.app.e2e.withdraw.WITHDRAW_SCENARIOS
import com.flipcash.app.e2e.withdraw.WithdrawLedger
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import io.grpc.Status
import kotlinx.serialization.json.JsonObject

/** What the scripted server does with one call. */
internal sealed interface ScriptedReply {
    /** The call-log outcome for this reply. */
    val outcome: String

    /** Answers with these serialized response bytes, then ends the call OK. */
    class Response(val bytes: ByteArray) : ScriptedReply {
        override val outcome = "ok"
    }

    /** Fails the call with a status the scenario's script names. */
    class Failure(val code: Status.Code) : ScriptedReply {
        override val outcome = code.name.lowercase()
    }

    /** Accepts the call, sends [first] and never completes it. */
    class Hold(val first: List<ByteArray>) : ScriptedReply {
        override val outcome = "held"
    }

    /** An allowlisted method: answers UNIMPLEMENTED. */
    data object Unimplemented : ScriptedReply {
        override val outcome = "unimplemented"
    }

    /** A method neither scripted nor allowlisted, in a record run: answers UNIMPLEMENTED. */
    data object Unscripted : ScriptedReply {
        override val outcome = "unscripted"
    }

    /** A call the scenario forbids. The caller logs it and stops the app. */
    class Violation(val reason: String) : ScriptedReply {
        override val outcome = "violation"
    }

    /** A forbidden call answered PERMISSION_DENIED instead of stopping the app. Logged as a violation. */
    class Refused(val reason: String) : ScriptedReply {
        override val outcome = "violation"
    }
}

interface ScriptedFeature {
    val id: String
    fun ScriptedCalls.register()
}

class ScriptedState internal constructor(scenario: ScriptedScenario) {
    internal val user = userId(scenario.account.userId.hexBytes())
    val profiles = mutableMapOf(user to scenario.account.displayName)
    var balance = scenario.balance.usdfQuarks
    internal var featureState: Any? = null

    /** The login's owner public key, in memory only. The payment rules check the payer against it. */
    internal var owner: ByteString? = null

    /** Set only in a withdrawal scenario, because the base handlers read it too. */
    internal val withdrawal: WithdrawLedger? =
        if (scenario.id in WITHDRAW_SCENARIOS) WithdrawLedger(scenario.id, scenario.seed) else null
}

class ScriptedCalls internal constructor(val state: ScriptedState, val seed: JsonObject) {
    class Call internal constructor(val request: ByteArray, val number: Int, val state: ScriptedState)

    internal class Handler(
        val failure: Status.Code? = null,
        val admit: Call.() -> Unit = {},
        val answer: (Call.() -> ByteArray)? = null,
        val first: Call.() -> List<ByteArray> = { emptyList() },
    )

    internal val handlers = mutableMapOf<String, Handler>()

    fun reply(method: String, admit: Call.() -> Unit = {}, answer: Call.() -> ByteArray) =
        add(method, Handler(admit = admit, answer = answer))

    fun failOnce(
        method: String,
        status: Status.Code = Status.Code.UNAVAILABLE,
        admit: Call.() -> Unit = {},
        answer: Call.() -> ByteArray,
    ) = add(method, Handler(status, admit, answer))

    fun hold(method: String, first: (Call.() -> ByteArray)? = null) = holdAll(method) { listOfNotNull(first?.invoke(this)) }

    /** A held call whose opening data takes more than one message. */
    fun holdAll(method: String, first: Call.() -> List<ByteArray>) = add(method, Handler(first = first))

    private fun add(method: String, handler: Handler) {
        if (handlers.put(method, handler) != null) throw ScriptedViolation("duplicate builder for $method")
    }
}

internal class ScriptedResponder(
    val scenario: ScriptedScenario,
    private val allowlisted: Set<String>,
    private val isRecording: Boolean,
    features: Set<ScriptedFeature>,
) {
    private val state = ScriptedState(scenario)
    private val calls = mutableMapOf<String, Int>()
    private val handlers: Map<String, ScriptedCalls.Handler>

    init {
        val byId = features.associateBy { it.id }
        if (byId.size != features.size || ScriptedScenario.BASE in byId) {
            throw ScriptedViolation("duplicate or reserved feature id")
        }
        val base = ScriptedCalls(state, scenario.seed).apply { registerBase() }
        val feature = ScriptedCalls(state, scenario.seed)
        if (scenario.id != ScriptedScenario.BASE) {
            val selected = byId[scenario.id] ?: throw ScriptedViolation("unknown feature ${scenario.id}")
            if (SUBMIT_INTENT in scenario.featureMethods) throw ScriptedViolation("cannot replace SubmitIntent")
            with(selected) { feature.register() }
            // After merging, a base handler could hide a missing override or an undeclared replacement.
            if (feature.handlers.keys != scenario.featureMethods) {
                throw ScriptedViolation("feature methods differ from registrations")
            }
        }
        handlers = base.handlers + feature.handlers
        if (handlers.keys != scenario.calls.keys) throw ScriptedViolation("scenario methods differ from registrations")
        handlers.forEach { (method, handler) ->
            val script = scenario.calls.getValue(method).script
            if ((method in scenario.hold) != (handler.answer == null)) throw ScriptedViolation("hold mismatch for $method")
            if (method == SUBMIT_INTENT && script != listOf("ok")) {
                throw ScriptedViolation("SubmitIntent requires exactly one ok")
            }
            val failure = handler.failure
            if (failure != null) {
                if (failure == Status.Code.OK || script != listOf(failure.name.lowercase(), "ok")) {
                    throw ScriptedViolation("failOnce mismatch for $method")
                }
            } else if (script?.any { it != "ok" } == true) {
                throw ScriptedViolation("reply mismatch for $method")
            }
        }
    }

    @Synchronized
    internal fun <T> withState(block: ScriptedState.() -> T): T = state.block()

    /** What a held [method] would open with now, for the streams already open. */
    @Synchronized
    internal fun heldMessages(method: String): List<ByteArray> =
        handlers.getValue(method).first(ScriptedCalls.Call(ByteArray(0), 1, state))

    /**
     * Admission, counting and building a reply share the same session lock, across all channels.
     * With [counted] false the call does not use up its script: a payment's admission, whose one
     * `ok` is its settlement, which the ledger allows once.
     */
    @Synchronized
    fun respond(method: String, request: ByteArray, counted: Boolean = true): ScriptedReply {
        val handler = handlers[method] ?: return when {
            method in allowlisted -> ScriptedReply.Unimplemented
            isRecording -> ScriptedReply.Unscripted
            else -> ScriptedReply.Violation("$method is neither scripted nor allowlisted")
        }
        return try {
            val number = (calls[method] ?: 0) + 1
            val call = ScriptedCalls.Call(request, number, state)
            val answer = handler.answer ?: return ScriptedReply.Hold(handler.first(call))
            handler.admit(call)
            val script = scenario.calls.getValue(method).script
            if (counted) {
                if (script != null && number > script.size) return ScriptedReply.Violation("$method past its script")
                calls[method] = number
            }
            if (number == 1 && handler.failure != null) return ScriptedReply.Failure(handler.failure)
            ScriptedReply.Response(answer(call))
        } catch (refusal: ScriptedRefusal) {
            ScriptedReply.Refused(refusal.reason)
        } catch (violation: ScriptedViolation) {
            ScriptedReply.Violation(violation.reason)
        } catch (e: Exception) {
            if (e is InvalidProtocolBufferException && method == SUBMIT_INTENT && SUBMIT_INTENT_PAYMENT in handlers) {
                ScriptedReply.Refused("SubmitIntent did not decode")
            } else ScriptedReply.Violation("$method request does not decode")
        }
    }
}
