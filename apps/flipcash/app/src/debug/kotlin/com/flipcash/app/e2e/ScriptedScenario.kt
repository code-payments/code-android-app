package com.flipcash.app.e2e

import io.grpc.Status
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant

/**
 * A deterministic UI scenario, decoded from the canonical `chat-send-retry.json`
 * (`test-vectors/scenarios/e2e/`). The decoder is strict: an unknown key, an unknown reply
 * name or a malformed id fails closed, so a scenario this app cannot serve never half-runs.
 */
@Serializable
data class ScriptedScenario(
    val schema: Int,
    val id: String,
    val account: Account,
    val balance: Balance,
    val chat: Chat,
    val rpc: Map<String, Entry>,
    val hold: List<String>,
    val platforms: Map<String, Platform> = emptyMap(),
) {
    @Serializable
    data class Account(val userId: String, val displayName: String)

    @Serializable
    data class Balance(val usdfQuarks: Long)

    @Serializable
    data class Chat(
        val id: String,
        val title: String,
        val isPrivate: Boolean,
        val rules: List<String>,
        val createdAt: String,
        val members: List<Member>,
        val messages: List<Message>,
    )

    @Serializable
    data class Member(val userId: String, val displayName: String)

    @Serializable
    data class Message(val id: Long, val senderId: String, val text: String, val sentAt: String)

    @Serializable
    data class Entry(
        val reply: String,
        val script: List<String>? = null,
        val optional: Boolean = false,
    )

    /** What one app adds to the shared `rpc`: methods only it calls, and shared methods it may skip. */
    @Serializable
    data class Platform(
        val rpc: Map<String, Entry> = emptyMap(),
        val optional: List<String> = emptyList(),
    )

    /** The methods this app scripts: the shared `rpc` plus the `android` platform's own. */
    val calls: Map<String, Entry> get() = rpc + (platforms[PLATFORM]?.rpc ?: emptyMap())

    val userIdBytes: ByteArray get() = account.userId.hexBytes()
    val chatIdBytes: ByteArray get() = chat.id.hexBytes()

    /** Every reply name the responder can answer. */
    companion object {
        /** The key of this app's object under `platforms`. */
        const val PLATFORM = "android"

        val replies = setOf(
            "unauthenticatedFlags", "login", "profile", "openAccountsOnly", "balance", "usdfMint",
            "hold", "groupFeed", "emptyFeed", "chat", "messages", "unchanged", "echo",
            "registeredUserFlags",
        )

        private val json = Json { ignoreUnknownKeys = false }

        /** Decodes and validates `text`. Throws [ScriptedViolation] on anything the app cannot serve. */
        fun decode(text: String): ScriptedScenario {
            val scenario = try {
                json.decodeFromString(serializer(), text)
            } catch (e: Exception) {
                throw ScriptedViolation("scenario does not decode: ${e.message}")
            }
            scenario.validate()
            return scenario
        }
    }

    private fun validate() {
        if (schema != 1) throw ScriptedViolation("scenario schema $schema is not supported")
        platforms.forEach { (name, platform) ->
            if (name != PLATFORM && name != "ios") throw ScriptedViolation("platforms names unknown platform $name")
            platform.rpc.forEach { (method, entry) ->
                if (method in rpc) throw ScriptedViolation("platforms.$name repeats the shared method $method")
                if (entry.optional || entry.reply == "hold") throw ScriptedViolation("platforms.$name.$method cannot be optional or held")
            }
            platform.optional.forEach { method ->
                if (rpc[method] == null || rpc[method]?.reply == "hold" || rpc[method]?.optional == true) {
                    throw ScriptedViolation("platforms.$name.optional names $method, which is not a required shared method")
                }
            }
            if (platform.optional.toSet().size != platform.optional.size) {
                throw ScriptedViolation("platforms.$name.optional lists a method twice")
            }
        }
        calls.forEach { (method, entry) ->
            if (entry.reply !in replies) throw ScriptedViolation("$method names reply ${entry.reply}, which this app cannot serve")
            entry.script?.forEach { step ->
                if (step != "ok" && statusOf(step) == null) throw ScriptedViolation("$method scripts unknown status $step")
            }
        }
        hold.forEach { method ->
            if (rpc[method]?.reply != "hold") throw ScriptedViolation("$method is held but not scripted as hold")
        }
        // The other direction too, as iOS checks it: a method scripted as hold must be listed.
        calls.forEach { (method, entry) ->
            if (entry.reply == "hold" && method !in hold) {
                throw ScriptedViolation("$method is scripted as hold but not listed in hold")
            }
        }
        if (chat.isPrivate || chat.rules.isNotEmpty()) {
            throw ScriptedViolation("the chat must be non-private with no rules")
        }
        listOf(account.userId, chat.id).plus(chat.members.map { it.userId }).plus(chat.messages.map { it.senderId })
            .forEach { it.hexBytes() }
        Instant.parse(chat.createdAt)
        chat.messages.forEach { Instant.parse(it.sentAt) }
    }
}

/** A call or input the scenario forbids. */
class ScriptedViolation(val reason: String) : Exception(reason)

/** A request the scenario refuses with PERMISSION_DENIED instead of stopping the app. */
class ScriptedRefusal(val reason: String) : Exception(reason)

/** The methods an app may call that the scenario answers UNIMPLEMENTED, measured per platform. */
@Serializable
data class ScriptedAllowlist(val scenario: String, val unimplemented: List<String>) {
    companion object {
        private val json = Json { ignoreUnknownKeys = false }

        fun decode(text: String): ScriptedAllowlist = try {
            json.decodeFromString(serializer(), text)
        } catch (e: Exception) {
            throw ScriptedViolation("allowlist does not decode: ${e.message}")
        }
    }
}

internal fun statusOf(name: String): Status.Code? =
    Status.Code.values().firstOrNull { it.name.equals(name, ignoreCase = true) }

internal fun String.hexBytes(): ByteArray {
    if (length % 2 != 0 || isEmpty()) throw ScriptedViolation("'$this' is not hex")
    return ByteArray(length / 2) { i ->
        val pair = substring(i * 2, i * 2 + 2)
        pair.toIntOrNull(16)?.toByte() ?: throw ScriptedViolation("'$this' is not hex")
    }
}
