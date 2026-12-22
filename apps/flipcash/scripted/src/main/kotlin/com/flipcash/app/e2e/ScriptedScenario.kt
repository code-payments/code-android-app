package com.flipcash.app.e2e

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** The shared schema 2 methods with Android's additions and minimum call counts applied. */
internal class ScriptedScenario private constructor(
    val id: String,
    val account: Account,
    val balance: Balance,
    val seed: JsonObject,
    val rpc: Map<String, Entry>,
    val hold: Set<String>,
    private val platforms: Map<String, Platform>,
    val featureMethods: Set<String> = emptySet(),
) {
    @Serializable
    data class Account(val userId: String, val displayName: String)

    @Serializable
    data class Balance(val usdfQuarks: Long)

    @Serializable
    data class Entry(val script: List<String>? = null, val optional: Boolean = false)

    @Serializable
    private data class Platform(
        val rpc: Map<String, JsonObject> = emptyMap(),
        val optional: List<String> = emptyList(),
    )

    @Serializable
    private data class Base(
        val schema: Int,
        val id: String,
        val account: Account,
        val balance: Balance,
        val rpc: Map<String, JsonObject>,
        val hold: List<String>,
        val platforms: Map<String, Platform>,
    )

    @Serializable
    private data class Feature(
        val schema: Int,
        val id: String,
        val base: String,
        val seeds: Seeds,
        val rpc: Map<String, JsonObject>,
        val hold: List<String> = emptyList(),
        val platforms: Map<String, Platform> = emptyMap(),
    )

    @Serializable
    private data class Seeds(val default: JsonObject)

    val calls = rpc + platforms["android"]?.rpc.orEmpty().entriesForPlatform()
    val optional = rpc.filterValues { it.optional }.keys + platforms["android"]?.optional.orEmpty()

    companion object {
        const val BASE = "scripted-base"
        val validId = Regex("[a-z0-9-]+")

        fun decode(baseText: String, id: String = BASE, featureText: String? = null): ScriptedScenario =
            try {
                val base = Json.decodeFromString<Base>(baseText)
                require(base.schema == 2 && base.id == BASE)
                base.account.userId.hexBytes()
                val shared = base.rpc.entriesForPlatform()
                val held = validateHold(shared, base.hold)
                val platforms = mergePlatforms(shared, held, emptyMap(), base.platforms)
                if (id == BASE) {
                    require(featureText == null)
                    ScriptedScenario(id, base.account, base.balance, JsonObject(emptyMap()), shared, held, platforms)
                } else {
                    val feature = Json.decodeFromString<Feature>(requireNotNull(featureText))
                    require(validId.matches(id) && feature.schema == 2 && feature.id == id && feature.base == BASE)
                    val added = feature.rpc.entriesForPlatform()
                    val rpc = shared + added
                    val hold = (held - added.keys) + validateHold(added, feature.hold)
                    ScriptedScenario(
                        id, base.account, base.balance, feature.seeds.default, rpc, hold,
                        mergePlatforms(rpc, hold, platforms, feature.platforms),
                        featureMethods = added.keys + feature.platforms["android"]?.rpc.orEmpty().keys,
                    )
                }
            } catch (e: IllegalArgumentException) {
                throw ScriptedViolation("invalid scenario: $id")
            }

        private fun Map<String, JsonObject>.entriesForPlatform() = mapValues { (method, raw) ->
            require(method.matches(methodName))
            val entry = Json.decodeFromJsonElement<Entry>(raw)
            if ("script" in raw) require(!entry.script.isNullOrEmpty() && !entry.optional)
            entry
        }

        private fun validateHold(rpc: Map<String, Entry>, hold: List<String>): Set<String> {
            require(rpc.isNotEmpty() && hold.distinct().size == hold.size)
            require(hold.all { rpc[it] == Entry() })
            return hold.toSet()
        }

        private fun mergePlatforms(
            rpc: Map<String, Entry>,
            hold: Set<String>,
            inherited: Map<String, Platform>,
            added: Map<String, Platform>,
        ): Map<String, Platform> = (inherited.keys + added.keys).associateWith { name ->
            require(name == "android" || name == "ios")
            val previous = inherited[name] ?: Platform()
            val extra = added[name] ?: Platform()
            require(extra.rpc.keys.none { it in previous.rpc })
            val combined = previous.rpc + extra.rpc
            combined.entriesForPlatform().forEach { (method, entry) ->
                require(method !in rpc && !entry.optional)
            }
            val optional = previous.optional + extra.optional
            require(optional.distinct().size == optional.size)
            require(optional.all { rpc[it]?.optional == false && it !in hold })
            Platform(combined, optional)
        }
    }
}

internal class ScriptedViolation(val reason: String) : Exception(reason)

internal class ScriptedRefusal(val reason: String) : Exception(reason)

private val methodName = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_]+")

@Serializable
internal data class ScriptedAllowlist(val scenario: String, val unimplemented: List<String>) {
    companion object {
        fun decode(text: String): ScriptedAllowlist = try {
            Json.decodeFromString<ScriptedAllowlist>(text).also { list ->
                require(list.unimplemented.all(methodName::matches))
            }
        } catch (e: IllegalArgumentException) {
            throw ScriptedViolation("invalid allowlist")
        }
    }
}

internal fun String.hexBytes(): ByteArray {
    if (length % 2 != 0 || isEmpty()) throw ScriptedViolation("invalid hex id")
    return ByteArray(length / 2) { i ->
        val pair = substring(i * 2, i * 2 + 2)
        pair.toIntOrNull(16)?.toByte() ?: throw ScriptedViolation("invalid hex id")
    }
}
