package com.flipcash.shared.chat.internal

import com.flipcash.app.persistence.sources.ChatDraftDataSource
import com.flipcash.app.persistence.sources.ChatDraftRecord
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatDraft
import com.flipcash.shared.chat.ChatDraftReply
import com.flipcash.shared.chat.ChatDraftSnapshot
import com.flipcash.shared.chat.ChatDraftStore
import com.getcode.utils.TraceType
import com.getcode.utils.hexEncodedString
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ChatDraftStore] over the `chat_draft` table.
 *
 * The reply target is serialized here rather than in the data source because its shape is this
 * module's: the row stores a blob, and what the blob means is the composer's business.
 */
@Singleton
class RealChatDraftStore internal constructor(
    private val dataSource: ChatDraftDataSource,
    dispatchers: DispatcherProvider,
    private val now: () -> Long,
) : ChatDraftStore {

    @Inject
    constructor(
        dataSource: ChatDraftDataSource,
        dispatchers: DispatcherProvider,
    ) : this(dataSource, dispatchers, System::currentTimeMillis)

    // Deliberately not a caller's scope: [saveInBackground]'s two callers are a ViewModel scope
    // that has just been cancelled and a process about to be backgrounded, so a write parented to
    // either would be cancelled at exactly the moment it matters.
    private val scope = CoroutineScope(dispatchers.IO + SupervisorJob())

    // Every write takes this lock. kotlinx's Mutex hands it out in the order it was asked for, so
    // writes land in call order and the last one asked for is the one left on disk: a flush from a
    // closing chat can't overwrite the empty draft a send saved after it.
    private val writes = Mutex()

    override suspend fun load(chatId: ChatId): ChatDraft? {
        val record = dataSource.get(chatId.hex) ?: return null
        return ChatDraft(
            text = record.text,
            replyTarget = record.replyTargetJson?.let { decodeReply(it) },
            savedAt = record.savedAt,
        )
    }

    override suspend fun save(chatId: ChatId, snapshot: ChatDraftSnapshot) {
        writes.withLock { write(chatId.hex, snapshot) }
    }

    override fun saveInBackground(chatId: ChatId, snapshot: ChatDraftSnapshot) {
        // Undispatched so the lock is requested now, in call order, and not whenever the IO
        // dispatcher gets to this coroutine. Once it's held, the yield moves the write itself (the
        // reply target's encoding and the row read) off the caller, usually the main thread.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            writes.withLock {
                yield()
                write(chatId.hex, snapshot)
            }
        }
    }

    override suspend fun clear(chatId: ChatId) {
        writes.withLock { dataSource.delete(chatId.hex) }
    }

    override suspend fun clearAll() {
        writes.withLock { dataSource.clear() }
    }

    /**
     * Writes [snapshot] unless the row already holds it. The check reads the row rather than
     * remembering past writes: the database is per-account and drafts outlive a logout, so a memory
     * of what was written could belong to another account's file. A read costs less than a write,
     * which also wakes everything observing the table.
     */
    private suspend fun write(hex: String, snapshot: ChatDraftSnapshot) {
        val replyTargetJson = snapshot.replyTarget?.let { json.encodeToString(it) }
        val stored = dataSource.get(hex)
        if (snapshot.isEmpty) {
            if (stored != null) dataSource.delete(hex)
            return
        }
        if (stored?.text == snapshot.text && stored.replyTargetJson == replyTargetJson) return
        dataSource.upsert(
            ChatDraftRecord(
                chatIdHex = hex,
                text = snapshot.text,
                replyTargetJson = replyTargetJson,
                savedAt = now(),
            )
        )
    }

    /**
     * A reply target that no longer parses costs the strip and not the words: the text is the part
     * that exists nowhere else, so a blob written by an older shape of [ChatDraftReply] degrades to
     * a plain draft rather than taking the draft down with it.
     */
    private fun decodeReply(blob: String): ChatDraftReply? =
        runCatching { json.decodeFromString<ChatDraftReply>(blob) }
            .onFailure {
                trace(
                    tag = TAG,
                    message = "dropping unreadable reply target",
                    error = it,
                    type = TraceType.Error,
                )
            }
            .getOrNull()

    // Matches ChatEntityMapper.chatIdHex, so a draft is keyed the same way as the chat's messages.
    private val ChatId.hex: String
        get() = bytes.toList().hexEncodedString()

    companion object {
        private const val TAG = "ChatDraftStore"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
