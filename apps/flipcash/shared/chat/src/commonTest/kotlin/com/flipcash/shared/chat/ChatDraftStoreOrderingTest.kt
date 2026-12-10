package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatDraftDataSource
import com.flipcash.app.persistence.sources.ChatDraftRecord
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.internal.RealChatDraftStore
import com.flipcash.shared.chat.testing.TestDispatchers
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Draft writes land in the order they were asked for, whichever path asked, and a write that
 * would leave the row as it already is doesn't reach the database.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatDraftStoreOrderingTest {

    private val chatId = ChatId(hex = "a1b2c3d4")
    private val rows = mutableMapOf<String, ChatDraftRecord>()

    /** Writes of [slowText] take 100 ms, so a later write can finish first if nothing orders them. */
    private var slowText: String? = null

    private val dataSource = mockk<ChatDraftDataSource>().also { source ->
        coEvery { source.get(any()) } answers { rows[firstArg<String>()] }
        coEvery { source.upsert(any()) } coAnswers {
            val record = firstArg<ChatDraftRecord>()
            if (record.text == slowText) delay(100)
            rows[record.chatIdHex] = record
        }
        coEvery { source.delete(any()) } answers { rows.remove(firstArg<String>()); Unit }
        coEvery { source.clear() } answers { rows.clear() }
    }

    private fun TestScope.store() = RealChatDraftStore(dataSource, TestDispatchers(testScheduler)) { 0L }

    private fun draft(text: String) = ChatDraftSnapshot(text = text, replyTarget = null)

    @Test
    fun `a background flush doesn't land after a later save`() = runTest {
        val store = store()

        // onCleared flushes "hi", then the reopened chat's composer is emptied and saved.
        store.saveInBackground(chatId, draft("hi"))
        store.save(chatId, ChatDraftSnapshot.Empty)
        advanceUntilIdle()

        assertNull(store.load(chatId))
    }

    @Test
    fun `background writes land in the order they were asked for`() = runTest {
        val store = store()
        slowText = "first"

        store.saveInBackground(chatId, draft("first"))
        store.saveInBackground(chatId, draft("second"))
        advanceUntilIdle()

        assertEquals("second", store.load(chatId)?.text)
    }

    @Test
    fun `a background write starts on the IO dispatcher, not the caller`() = runTest {
        val store = store()

        // The caller is the main thread closing a chat: encoding the reply target and reading the
        // row belong after the hop to IO, not before it.
        store.saveInBackground(chatId, draft("hi"))
        coVerify(exactly = 0) { dataSource.get(any()) }

        advanceUntilIdle()
        assertEquals("hi", store.load(chatId)?.text)
    }

    @Test
    fun `an unchanged draft is not written again`() = runTest {
        val store = store()

        store.save(chatId, draft("hi"))
        store.save(chatId, draft("hi"))
        store.saveInBackground(chatId, draft("hi"))
        store.save(chatId, ChatDraftSnapshot.Empty)
        store.save(chatId, ChatDraftSnapshot.Empty)
        advanceUntilIdle()

        coVerify(exactly = 1) { dataSource.upsert(any()) }
        coVerify(exactly = 1) { dataSource.delete(any()) }
    }

    @Test
    fun `clearing lets the same draft be written again`() = runTest {
        val store = store()

        store.save(chatId, draft("hi"))
        store.clearAll()
        store.save(chatId, draft("hi"))
        store.clear(chatId)
        store.save(chatId, draft("hi"))

        assertEquals("hi", store.load(chatId)?.text)
        coVerify(exactly = 3) { dataSource.upsert(any()) }
    }

    @Test
    fun `a draft is written to another account's file even if it matched the last one`() = runTest {
        val store = store()

        store.save(chatId, draft("hi"))
        // Logout keeps drafts, and the next login opens a different per-account database: a group
        // chat both accounts belong to has the same id there, and no row yet.
        rows.clear()
        store.save(chatId, draft("hi"))

        assertEquals("hi", store.load(chatId)?.text)
        coVerify(exactly = 2) { dataSource.upsert(any()) }
    }
}
