package com.flipcash.app.tipping.internal.search

import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.getcode.opencode.model.core.ID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** Runs `test-vectors/group_list_search.json`, the cases iOS and Android both pass. */
abstract class GroupListSearchVectors {

    private val vectors: JsonObject = Json.parseToJsonElement(
        GroupListSearchVectors::class.java.classLoader!!
            .getResourceAsStream("group_list_search.json")!!
            .bufferedReader().use { it.readText() },
    ).obj

    private val label = vectors.str("inviteLinkLabel")!!

    @Test
    fun `the file is the one these tests were written against`() {
        assertEquals(24, vectors["excerptLead"]!!.prim.int)
        assertEquals(24, GroupListSearch.EXCERPT_LEAD)
        assertEquals("Invite link", label)
        assertEquals(12, cases("normalize").size)
        assertEquals(28, cases("match").size)
        assertEquals(15, cases("chats").size)
        assertEquals(10, cases("messages").size)
        assertEquals(15, cases("excerpts").size)
        assertEquals(7, cases("authors").size)
    }

    @Test
    fun `normalize`() = cases("normalize").forEach { case ->
        assertEquals(case.expect.str("query"), GroupListSearch.normalize(case.str("raw")!!), case.name)
    }

    @Test
    fun `match`() = cases("match").forEach { case ->
        val text = case.str("text")
        val query = case.str("query")!!
        val expect = case.expect
        val span = GroupListSearch.match(text, query)
        assertEquals(expect["matches"]!!.prim.content.toBoolean(), GroupListSearch.matches(text, query), case.name)
        assertEquals(expect.range("range"), span, case.name)
    }

    @Test
    fun `chats`() = cases("chats").forEach { case ->
        val scene = scene(case.str("scene")!!)
        scene.inBothOrders { stored -> chatsCase(case, scene, stored) }
    }

    private fun chatsCase(case: Case, scene: Scene, stored: List<StoredMessage>) {
        val senders = GroupListSearch.senders(stored)
        val found = GroupListSearch.chats(
            listed = scene.chats.filter { it.listed },
            query = case.str("query")!!,
            name = { it.name },
            people = { chat ->
                GroupListSearch.people(
                    members = chat.members.map { it.member },
                    viewerId = scene.viewer,
                    senders = senders[chat.chatId].orEmpty(),
                    knownName = scene.knownNames::get,
                )
            },
        ).map { it.chat.key to it.person }
        val expected = case.expected.map { it.obj.str("chat")!! to it.obj.str("person") }
        assertEquals(expected, found, case.name)
    }

    @Test
    fun `messages`() = cases("messages").forEach { case ->
        val scene = scene(case.str("scene")!!)
        val listed = scene.chats.filter { it.listed }.map { it.chatId }.toSet()
        scene.inBothOrders { stored ->
            val found = GroupListSearch.listedHits(
                GroupListSearch.hits(stored, case.str("query")!!, label),
                listed,
            ).map { Triple(scene.chatKey(it.chatId), it.messageId, it.text) }
            val expected = case.expected.map {
                Triple(it.obj.str("chat")!!, it.obj["message"]!!.prim.long, it.obj.str("text")!!)
            }
            assertEquals(expected, found, case.name)
        }
    }

    @Test
    fun `excerpts`() = cases("excerpts").forEach { case ->
        val excerpt = GroupListSearch.excerpt(case.str("text")!!, case.str("query")!!)
        assertEquals(case.expect.str("excerpt"), excerpt.text, case.name)
        assertEquals(case.expect.range("range"), excerpt.match, case.name)
    }

    @Test
    fun `authors`() = cases("authors").forEach { case ->
        val scene = scene(case.str("scene")!!)
        val stored = scene.stored.single { it.message.messageId == case.json["message"]!!.prim.long }
        val chat = scene.chats.single { it.chatId == stored.chatId }
        val text = GroupListSearch.searchableText(stored.message.content)!!
        val hit = MessageHit(
            chatId = stored.chatId,
            messageId = stored.message.messageId,
            senderId = stored.message.senderId,
            isFromSelf = stored.message.isFromSelf,
            text = text,
            sentAt = stored.message.timestamp,
        )
        val author = GroupListSearch.snippet(
            hit = hit,
            isGroup = chat.isGroup,
            viewerId = scene.viewer,
            memberName = { id -> chat.members.firstOrNull { it.member.userId == id }?.member?.userProfile?.displayName },
            knownName = scene.knownNames::get,
            query = text,
        ).author
        val expect = case.expect
        when (expect.str("author")) {
            "self" -> assertEquals(Author.Self, author, case.name)
            "none" -> assertEquals(Author.None, author, case.name)
            "name" -> assertEquals(Author.Named(expect.str("name")!!), author, case.name)
            else -> error("unknown author ${expect.str("author")}")
        }
    }

    // --- scenes ---

    private class SceneMember(val member: ChatMember)

    private class SceneChat(
        val key: String,
        val chatId: ChatId,
        val name: String,
        val isGroup: Boolean,
        val listed: Boolean,
        val members: List<SceneMember>,
    )

    private class Scene(
        val viewer: ID,
        val knownNames: Map<ID, String>,
        val chats: List<SceneChat>,
        val stored: List<StoredMessage>,
    ) {
        fun chatKey(chatId: ChatId) = chats.single { it.chatId == chatId }.key

        /** The store hands messages back in no particular order, so each case runs on both. */
        fun inBothOrders(run: (List<StoredMessage>) -> Unit) {
            run(stored)
            run(stored.reversed())
        }
    }

    private fun id(name: String): ID = name.encodeToByteArray().toList()

    private fun scene(name: String): Scene {
        val json = vectors["scenes"]!!.obj[name]!!.obj
        val chats = json["chats"]!!.array.mapIndexed { index, element ->
            val chat = element.obj
            SceneChat(
                key = chat.str("id")!!,
                chatId = ChatId(byteArrayOf((index + 1).toByte())),
                name = chat.str("name")!!,
                isGroup = chat.str("type") == "group",
                listed = chat["listed"]!!.prim.content.toBoolean(),
                members = chat["members"]!!.array.map { member ->
                    val m = member.obj
                    SceneMember(
                        ChatMember(
                            userId = id(m.str("id")!!),
                            userProfile = UserProfile.Empty.copy(
                                displayName = m.str("name")!!,
                                username = m.str("handle"),
                            ),
                            pointers = emptyList(),
                        ),
                    )
                },
            )
        }
        val viewer = json.str("viewer")!!
        val stored = json["messages"]!!.array.map { element ->
            val m = element.obj
            val sentAt = Instant.fromEpochSeconds(m["sentAt"]!!.prim.long)
            val text = m.str("text")
            val content: MessageContent = when (m.str("kind")) {
                "text" -> MessageContent.Text(text!!)
                "deleted" -> MessageContent.Deleted(deletedTs = sentAt, deletedBy = null)
                "shareProfile" -> MessageContent.Widget(WidgetContent.ShareProfile(text!!))
                "media" -> MessageContent.Media(
                    items = emptyList(),
                    caption = MessageContent.Text(text!!),
                )
                else -> error("unknown kind ${m.str("kind")}")
            }
            val sender = m.str("sender")!!
            StoredMessage(
                chatId = chats.single { it.key == m.str("chat") }.chatId,
                message = ChatMessage(
                    messageId = m["id"]!!.prim.long,
                    senderId = id(sender),
                    content = listOf(content),
                    timestamp = sentAt,
                    unreadSeq = 0,
                    isFromSelf = sender == viewer,
                ),
            )
        }
        return Scene(
            viewer = id(viewer),
            knownNames = json["knownNames"]!!.obj.entries.associate { (key, value) -> id(key) to value.prim.content },
            chats = chats,
            stored = stored,
        )
    }

    // --- JSON ---

    private class Case(val json: JsonObject) {
        val name get() = json.str("name")!!
        val expect get() = json["expect"]!!.let { it as? JsonObject ?: JsonObject(emptyMap()) }
        val expected get() = json["expect"]!!.array
        fun str(key: String) = json.str(key)
    }

    private fun cases(key: String): List<Case> = vectors[key]!!.array.map { Case(it.obj) }
}

private val JsonElement.obj get() = this as JsonObject
private val JsonElement.array get() = this as JsonArray
private val JsonElement.prim get() = this as JsonPrimitive

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

private fun JsonObject.range(key: String): Span? =
    (this[key] as? JsonArray)?.let { Span(it[0].prim.int, it[1].prim.int) }
