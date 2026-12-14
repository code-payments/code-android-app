package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * `test-vectors/mention_invite_shared_group.json`, the shared-group search both apps answer. Synced
 * copy — a failure is fixed in the canonical fixture and re-synced to both platforms, never edited
 * here.
 */
class MentionInviteRulesVectorTest {

    @Test
    fun `candidate limit matches the fixture`() {
        assertEquals(fixture.getValue("candidateLimit").jsonPrimitive.int, MentionInviteRules.CANDIDATE_LIMIT)
    }

    @Test
    fun `shared group search matches every case`() = runTest {
        for (case in fixture.getValue("cases").jsonArray.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val expected = case.getValue("expected").jsonObject
            val rosters = case.getValue("rosters").jsonObject
            val chats = case.getValue("chats").jsonArray.map { it.jsonObject }.map { chat ->
                MentionInviteRules.Chat(
                    id = chatId(chat.getValue("id").jsonPrimitive.content),
                    isGroup = chat.getValue("isGroup").jsonPrimitive.boolean,
                    isPrivate = chat.getValue("isPrivate").jsonPrimitive.boolean,
                    lastActivity = Instant.fromEpochSeconds(chat.getValue("lastActivity").jsonPrimitive.long),
                )
            }

            val candidates = MentionInviteRules.candidates(chats, chatId(case.getValue("current").jsonPrimitive.content))
            assertEquals(chatIds(expected, "candidates"), candidates, "$name: candidates")

            val reads = mutableListOf<ChatId>()
            val shared = MentionInviteRules.sharedGroup(
                person = userId(case.getValue("person").jsonPrimitive.content),
                candidates = candidates,
                budget = MentionInviteRules.SEARCH_BUDGET,
            ) { id ->
                reads += id
                val roster = rosters.getValue(id.bytes.toHexString()).jsonObject
                MentionInviteRules.RosterRead(
                    members = roster.getValue("members").jsonArray.map { userId(it.jsonPrimitive.content) }.toSet(),
                    listed = roster.getValue("listed").jsonPrimitive.int,
                    memberCount = roster.getValue("memberCount").jsonPrimitive.long,
                )
            }

            assertEquals(chatIds(expected, "reads"), reads, "$name: reads")
            val sharedGroup = expected.getValue("sharedGroup")
            assertEquals(
                if (sharedGroup is JsonNull) null else chatId(sharedGroup.jsonPrimitive.content),
                shared,
                "$name: sharedGroup",
            )
        }
    }

    private val fixture: JsonObject = Json.parseToJsonElement(
        javaClass.classLoader!!
            .getResourceAsStream("mention_invite_shared_group.json")!!
            .bufferedReader().use { it.readText() }
    ).jsonObject

    private fun chatId(hex: String) = ChatId(hex.hexToByteArray())

    private fun chatIds(expected: JsonObject, key: String) =
        expected.getValue(key).jsonArray.map { chatId(it.jsonPrimitive.content) }

    private fun userId(name: String): ID = name.encodeToByteArray().toList()
}
