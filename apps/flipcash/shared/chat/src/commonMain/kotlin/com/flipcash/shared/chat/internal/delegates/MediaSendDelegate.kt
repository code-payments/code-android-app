package com.flipcash.shared.chat.internal.delegates

import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.OpenDatabase
import com.flipcash.app.persistence.sources.PendingMediaDataSource
import com.flipcash.app.persistence.sources.PendingMediaRecord
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.SendMessageError
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.DeliveryStatus
import com.flipcash.services.models.chat.ImageMetadata
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.MediaItemRendition
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.DmPhotoRefused
import com.flipcash.shared.chat.internal.OutgoingEncryption
import com.flipcash.shared.chat.media.ChatMediaSending
import com.flipcash.shared.chat.media.ChatMediaSendPlan
import com.flipcash.shared.chat.media.ChatMediaUploadState
import com.flipcash.shared.chat.media.ChatMediaUploads
import com.flipcash.shared.chat.media.DmPhotoBinding
import com.flipcash.shared.chat.media.MediaSendProgress
import com.flipcash.shared.chat.media.UploadedPhoto
import com.flipcash.shared.chat.media.toMediaItem
import com.getcode.opencode.model.core.RandomId
import com.getcode.utils.TraceType
import com.getcode.utils.hexEncodedString
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import com.flipcash.shared.chat.media.ChatPhoto
import com.flipcash.shared.chat.media.SentPhotoPreviews
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock

/**
 * Sends photo messages: a pending row per photo up front, then, once every upload in the send has
 * settled, a post per row in chip order. See [ChatMediaSending].
 *
 * What is queued is in `pending_media`, so a photo survives the process. The photo's own file and
 * state are [ChatMediaUploads]'; this decides what happens to the message around them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class MediaSendDelegate internal constructor(
    private val messaging: MessagingDelegate,
    private val messagingController: ChatMessagingController,
    private val messageDataSource: ChatMessageDataSource,
    private val metadataDataSource: ChatMetadataDataSource,
    private val pendingMedia: PendingMediaDataSource,
    private val uploads: ChatMediaUploads,
    private val outgoing: OutgoingEncryption,
    private val userManager: UserManager,
    private val scope: CoroutineScope,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : ChatMediaSending {

    @Inject
    internal constructor(
        messaging: MessagingDelegate,
        messagingController: ChatMessagingController,
        messageDataSource: ChatMessageDataSource,
        metadataDataSource: ChatMetadataDataSource,
        pendingMedia: PendingMediaDataSource,
        uploads: ChatMediaUploads,
        outgoing: OutgoingEncryption,
        userManager: UserManager,
        dispatchers: DispatcherProvider,
    ) : this(
        messaging, messagingController, messageDataSource, metadataDataSource, pendingMedia, uploads,
        outgoing, userManager, CoroutineScope(SupervisorJob() + dispatchers.IO),
    )

    private val mapper = ChatEntityMapper()

    /** What the post of a row did past the upload, which the upload's own state doesn't say. */
    private sealed interface Stage {
        data object Sending : Stage
        data object Sent : Stage
        data class Failed(val retryable: Boolean, val chatId: ChatId) : Stage
    }

    private val stages = MutableStateFlow<Map<String, Stage>>(emptyMap())

    /** Client id hex to chip id, for every row this process is tracking. */
    private val chips = MutableStateFlow<Map<String, String>>(emptyMap())

    private val inFlight = HashSet<String>()

    init {
        // A photo whose post failed can still have reached the server, and its echo, on a resync
        // say, sends the row. Finish it as sent then, so the bubble stops offering a retry.
        scope.launch {
            stages
                .map { stages ->
                    stages.mapNotNull { (hex, stage) -> (stage as? Stage.Failed)?.let { hex to it.chatId } }.toMap()
                }
                .distinctUntilChanged()
                .flatMapLatest { failed ->
                    val selfId = userManager.accountId
                    if (failed.isEmpty() || selfId == null) flowOf(emptySet())
                    else messageDataSource.observeSentClientIds(selfId, failed)
                }
                .collect { sent ->
                    sent.forEach { hex ->
                        // A throw here would end the watch for the rest of the process.
                        runCatching { finishSentAfterFailure(hex) }.onFailure { e ->
                            if (e is CancellationException) throw e
                            trace(tag = TAG, message = "Couldn't finish a photo its echo sent", type = TraceType.Error, error = e)
                        }
                    }
                }
        }
    }

    override suspend fun sendMedia(
        chatId: ChatId,
        chipIds: List<String>,
        text: String,
        replyToMessageId: Long?,
    ): Result<List<String>> {
        val plan = ChatMediaSendPlan.build(chipIds, text, replyToMessageId)
        if (plan.isEmpty()) return Result.success(emptyList())
        if (chipIds.isEmpty()) {
            val message = plan.single() as ChatMediaSendPlan.Message.Text
            return messaging.sendMessage(chatId, message.text, message.replyTo).map { emptyList() }
        }
        if (chipIds.distinct().size != chipIds.size || chipIds.any { !uploads.has(it) }) {
            return Result.failure(IllegalArgumentException("Unknown or repeated photo"))
        }
        // A pending DM's photo goes only into the chat it was bound to at staging.
        if (chipIds.any { chip -> uploads.binding(chip)?.let { it.chatId != chatId } == true }) {
            return Result.failure(DmPhotoRefused("A photo was staged for another DM"))
        }
        // Before a bound photo is queued, its pair must still clear for the account that staged it.
        val bindings = chipIds.mapNotNull { uploads.binding(it) }.distinct()
        for (binding in bindings) {
            outgoing.dmPhotoCleared(binding).onFailure { return Result.failure(it) }
        }
        val session = session()
        val senderId = session.accountId
            ?: return Result.failure(IllegalStateException("Cannot send a photo without an account"))
        // The binding's owner is checked against the account in the same step that takes its
        // database, and both writes below go to that database, so the rows land under that owner.
        if (bindings.any { it.owner != senderId }) {
            return Result.failure(DmPhotoRefused("The account changed before the photo was queued"))
        }
        val database = session.database

        val createdAt = now()
        val queued = plan.filterIsInstance<ChatMediaSendPlan.Message.Media>().map { message ->
            val (width, height) = uploads.pixelSize(message.chip) ?: (1 to 1)
            Queued(
                clientMessageId = ClientMessageId(RandomId.toByteArray()),
                message = message,
                width = width,
                height = height,
            )
        }

        // The entries first: a refresh that lands between the two writes would otherwise delete a
        // row nothing yet says is a photo in flight. One transaction on the database the account
        // was checked with: an account switch closes it, which rolls both writes back rather than
        // sending the transcript row, caption and local file into the next account's database.
        // A sign-out that has not closed it yet is caught before the commit and rolls back too, so
        // a failure here always means nothing was written and the caller may take its files back.
        val written = runCatching {
            transaction(database) {
                queueWrites(chatId, queued, createdAt, senderId, database)
                if (session() != session) throw AccountChanged()
            }
        }
        written.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        if (written.isFailure) {
            trace(tag = TAG, message = "The account changed while photos were queued in $chatId", type = TraceType.Error, error = written.exceptionOrNull())
            return Result.failure(IllegalStateException("The account changed while the photo was queued"))
        }
        val hexes = queued.map { hex(it.clientMessageId) }
        if (session() != session) {
            // The rows committed for the account that queued them before it went. They and their
            // files are that account's now, resumed when it signs in again, so the caller must not
            // take the files back, and nothing here posts them for whoever is signed in.
            trace(tag = TAG, message = "The account changed just after photos were queued in $chatId", type = TraceType.Process)
            return Result.success(hexes)
        }
        queued.forEach { q -> SentPhotoPreviews.handOff(q.message.chip, hex(q.clientMessageId)) }
        chips.update { it + queued.associate { q -> hex(q.clientMessageId) to q.message.chip } }
        // A chip that failed before the send (offline, say) goes up again; its bubble waits on it.
        // A camera shot nobody confirmed was written is left failed for a retry by hand: read now,
        // its half-written file would fail for good or go up cut short.
        for (q in queued) {
            val state = uploads.current(q.message.chip)
            if (state is ChatMediaUploadState.Failed && state.retryable && !uploads.shotUnconfirmed(q.message.chip)) {
                uploads.retry(q.message.chip)
            }
        }
        synchronized(inFlight) { inFlight.addAll(hexes) }

        scope.launch {
            // A row this send never hands to post (the account changed, its record is gone, the
            // send was cancelled) gives its claim back here, so a later retry can post it.
            val unposted = hexes.toMutableSet()
            try {
                if (session() != session) return@launch
                val records = queued.mapNotNull { q -> pendingMedia.get(hex(q.clientMessageId)) }
                supervisorScope {
                    val settling = records.map { record -> async { settle(record) } }
                    // Every photo in the send finishes uploading before any of them posts, so the set
                    // posts back to back and lands as consecutive messages a moment apart, which is
                    // what draws it as one card stack. A photo that fails still fails on its own row;
                    // join waits for it without rethrowing, and its post reports the failure.
                    settling.forEach { it.join() }
                    records.zip(settling).forEachIndexed { i, (record, settled) ->
                        // The photos after this one move to just after it when it confirms, so a
                        // half-posted send keeps its order and its stack.
                        val following = records.drop(i + 1).map { it.clientIdHex }
                        // From here post owns the claim and releases it when it ends.
                        unposted -= record.clientIdHex
                        post(chatId, record, following, session) { settled.await() }
                    }
                }
            } finally {
                synchronized(inFlight) { inFlight.removeAll(unposted) }
            }
        }
        return Result.success(hexes)
    }

    private suspend fun queueWrites(
        chatId: ChatId,
        queued: List<Queued>,
        createdAt: Long,
        senderId: List<Byte>,
        database: OpenDatabase?,
    ) {
        pendingMedia.insert(
            queued.map { q ->
                PendingMediaRecord(
                    clientIdHex = hex(q.clientMessageId),
                    chatIdHex = mapper.chatIdHex(chatId),
                    fileName = fileName(q.message.chip),
                    caption = q.message.caption,
                    replyToMessageId = q.message.replyTo,
                    storedBlobIdHex = null,
                    // Before storage this says the photo must be sealed for the chat, so a
                    // restored chip keeps that after a restart.
                    sealedForHex = if (uploads.mustSeal(q.message.chip)) hex(chatId.bytes) else null,
                    width = q.width,
                    height = q.height,
                    blurhash = null,
                    sizeBytes = null,
                    createdAt = createdAt,
                    // A pending DM's first photo keeps who it is for, so a retry or a restart checks
                    // the same pair before it uploads or posts.
                    dmOwnerHex = uploads.binding(q.message.chip)?.owner?.hexEncodedString(),
                    dmRecipientHex = uploads.binding(q.message.chip)?.recipient?.hexEncodedString(),
                    dmRosterProofHex = uploads.binding(q.message.chip)?.rosterProof?.let { hex(it.bytes) },
                )
            },
            database,
        )
        queued.forEachIndexed { index, q ->
            val local = localContent(q.message.caption, q.message.replyTo, q.width, q.height, fileUri(q.message.chip))
            messageDataSource.insertPending(
                chatId = chatId,
                content = local,
                senderId = senderId,
                clientMessageId = q.clientMessageId,
                ordinal = index,
                database = database,
            )
        }
    }

    /** Thrown inside the queue transaction to roll it back when the account went before the commit. */
    private class AccountChanged : IllegalStateException("The account changed before the photo was queued")

    /** The signed-in account and its database, taken together with nothing suspending between. */
    private data class Session(val accountId: List<Byte>?, val database: OpenDatabase?)

    private fun session() = Session(userManager.accountId, OpenDatabase.current())

    private suspend fun transaction(database: OpenDatabase?, block: suspend () -> Unit) {
        if (database == null) block() else database.transaction(block)
    }

    override suspend fun retryMedia(chatId: ChatId, pendingClientIdHex: String): Result<Unit> {
        val record = pendingMedia.get(pendingClientIdHex)
            ?: return Result.failure(IllegalStateException("Nothing left to retry for $pendingClientIdHex"))
        val chip = chipId(record)
        if (!uploads.has(chip)) track(record)
        if (!synchronized(inFlight) { inFlight.add(pendingClientIdHex) }) return Result.success(Unit)

        messageDataSource.retryPending(chatId, pendingClientIdHex)
        stages.update { it - pendingClientIdHex }
        chips.update { it + (pendingClientIdHex to chip) }
        if (uploads.current(chip) is ChatMediaUploadState.Failed) uploads.retry(chip)
        scope.launch { post(chatId, record) }
        return Result.success(Unit)
    }

    override fun observeMediaSendProgress(): Flow<Map<String, MediaSendProgress>> =
        combine(chips, stages, uploads.allStates) { chips, stages, states ->
            chips.mapNotNull { (hex, chip) ->
                val progress = when (val stage = stages[hex]) {
                    Stage.Sending -> MediaSendProgress.Sending
                    Stage.Sent -> MediaSendProgress.Sent
                    is Stage.Failed -> MediaSendProgress.Failed(stage.retryable)
                    null -> when (val state = states[chip]) {
                        is ChatMediaUploadState.Preparing -> MediaSendProgress.Preparing
                        is ChatMediaUploadState.Uploading -> MediaSendProgress.Uploading(state.fraction)
                        is ChatMediaUploadState.Processing -> MediaSendProgress.Processing
                        is ChatMediaUploadState.Uploaded -> MediaSendProgress.Sending
                        is ChatMediaUploadState.Failed -> MediaSendProgress.Failed(state.retryable)
                        null -> return@mapNotNull null
                    }
                }
                hex to progress
            }.toMap()
        }.distinctUntilChanged()

    override suspend fun reconcilePendingMedia() {
        val selfId = userManager.accountId ?: return
        val records = pendingMedia.getAll().sortedBy { it.createdAt }
        if (records.isEmpty()) return

        val recentByChat = HashMap<String, List<ChatMessage>>()
        val resume = ArrayList<PendingMediaRecord>()
        for (record in records) {
            val chatId = mapper.chatIdFromHex(record.chatIdHex)
            val stored = record.storedBlobIdHex
            if (stored != null) {
                val recent = recentByChat.getOrPut(record.chatIdHex) {
                    messageDataSource.getRecentSentBy(chatId, selfId, RECENT_WINDOW)
                }
                val arrived = recent.firstOrNull { message -> message.carries(stored) }
                if (arrived != null) {
                    // The send got through before the process died; the stream already delivered it.
                    messageDataSource.confirmPending(chatId, mapper.clientMessageIdFromHex(record.clientIdHex), arrived, replaceContent = true)
                    discard(record)
                    continue
                }
                track(record)
                resume += record
            } else if (uploads.hasFile(record.fileName) || uploads.has(chipId(record))) {
                // A chip still live in this process (a re-login before the camera finished, so
                // no encoded copy yet) keeps its row and its original for the retry.
                track(record)
            } else {
                // Nothing to upload again: the file went with a cleared cache.
                discard(record)
            }
        }

        scope.launch {
            for (record in resume) {
                val chatId = mapper.chatIdFromHex(record.chatIdHex)
                // Stored rows survive the startup sweep as SENDING; a row that was failed anyway
                // goes back to it, since nothing here waits on the viewer.
                retryMedia(chatId, record.clientIdHex)
            }
        }
    }

    // region posting

    private class Queued(
        val clientMessageId: ClientMessageId,
        val message: ChatMediaSendPlan.Message.Media,
        val width: Int,
        val height: Int,
    )

    /**
     * Waits for the photo of [record] to finish uploading or fail, noting where it was stored as
     * soon as the server has it, so a send cut short by the process can tell it already went up.
     * Null when the upload is no longer tracked.
     */
    private suspend fun settle(record: PendingMediaRecord): ChatMediaUploadState? {
        var recorded = false
        return uploads.state(chipId(record))
            .onEach { state ->
                if (recorded) return@onEach
                val photo = (state as? ChatMediaUploadState.Processing)?.photo
                    ?: (state as? ChatMediaUploadState.Uploaded)?.photo
                    ?: (state as? ChatMediaUploadState.Failed)?.stored
                if (photo != null) {
                    recorded = true
                    recordStored(record.clientIdHex, photo)
                }
            }
            .first { it == null || it is ChatMediaUploadState.Uploaded || it is ChatMediaUploadState.Failed }
    }

    /** Waits for the photo of [record] through [settled], then posts its message and settles the row. */
    private suspend fun post(
        chatId: ChatId,
        record: PendingMediaRecord,
        following: List<String> = emptyList(),
        session: Session = session(),
        settled: suspend () -> ChatMediaUploadState? = { settle(record) },
    ) {
        val hex = record.clientIdHex
        val clientMessageId = mapper.clientMessageIdFromHex(hex)
        try {
            val settled = settled()

            when (settled) {
                null -> fail(chatId, clientMessageId, hex, retryable = false, discard = record)
                is ChatMediaUploadState.Failed ->
                    fail(chatId, clientMessageId, hex, settled.retryable, discard = record.takeUnless { settled.retryable })
                is ChatMediaUploadState.Uploaded ->
                    postMessage(chatId, record, clientMessageId, settled.photo, following, session)
                else -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            trace(tag = TAG, message = "Photo send failed in $chatId", type = TraceType.Error, error = e)
            fail(chatId, clientMessageId, hex, retryable = true, discard = null)
        } finally {
            synchronized(inFlight) { inFlight.remove(hex) }
        }
    }

    private suspend fun postMessage(
        chatId: ChatId,
        record: PendingMediaRecord,
        clientMessageId: ClientMessageId,
        photo: UploadedPhoto,
        following: List<String>,
        session: Session,
    ) {
        val hex = record.clientIdHex
        // The row and the caption belong to the account that queued them: after a switch the
        // next account neither posts them nor has its database written for them.
        if (session() != session) return
        stages.update { it + (hex to Stage.Sending) }

        // A pending DM's first photo is checked against its binding before it is sealed into a
        // message and again with nothing waiting before the send: the account, the pair, a block
        // or the roster can change while it uploaded, and after a restart or a retry.
        val dm = dmBinding(record)
        if (dm != null) {
            dmCleared(dm, chatId, photo).onFailure { cause ->
                trace(tag = TAG, message = "Pending DM photo refused in $chatId", type = TraceType.Error, error = cause)
                fail(chatId, clientMessageId, hex, retryable = true, discard = null)
                return
            }
        }

        val content = sentContent(record, photo)
        val prepared = outgoing.prepare(chatId, content, blobSealedFor = photo.sealedFor).getOrElse { cause ->
            trace(tag = TAG, message = "Couldn't prepare photo in $chatId", type = TraceType.Error, error = cause)
            fail(chatId, clientMessageId, hex, retryable = true, discard = null)
            return
        }

        if (dm != null) {
            dmCleared(dm, chatId, photo).onFailure { cause ->
                trace(tag = TAG, message = "Pending DM photo refused in $chatId", type = TraceType.Error, error = cause)
                fail(chatId, clientMessageId, hex, retryable = true, discard = null)
                return
            }
        }
        if (session() != session) return
        messagingController.sendMessage(chatId, prepared.wire, clientMessageId)
            .map(prepared::echo)
            .onSuccess { serverMessage ->
                if (session() != session) return@onSuccess
                messageDataSource.confirmPending(
                    chatId, clientMessageId, serverMessage, replaceContent = true, followingClientIdHexes = following,
                )
                messaging.advanceReadPointer(chatId, serverMessage.messageId)
                metadataDataSource.updateLastMessageId(chatId, serverMessage.messageId)
                metadataDataSource.updateLastActivity(chatId, serverMessage.timestamp.toEpochMilliseconds())
                messaging.messageAccepted()
                finishSent(record, photo)
            }
            .onFailure { cause ->
                if (session() != session) return@onFailure
                // The echo got here before this answer and sent the row, so the server has the
                // photo whatever the answer says. Failing it would offer a retry on a sent bubble.
                if (messageDataSource.getPending(chatId, clientMessageId)?.deliveryStatus == DeliveryStatus.SENT) {
                    finishSent(record, photo)
                    return@onFailure
                }
                // A chat that stopped taking ciphertext won't take this blob on a retry either, and
                // a denied sender won't be let in by one.
                val denied = cause is SendMessageError.Denied
                val terminal = denied || cause is SendMessageError.EncryptionNotAllowed
                fail(chatId, clientMessageId, hex, retryable = !terminal, discard = record.takeIf { terminal }, denied = denied)
                if (denied) messaging.rereadAfterDenied(chatId)
            }
    }

    /**
     * Whether a first-DM photo bound by [dm] may be posted into [chatId]: the binding names that
     * chat, a photo that must be sealed was sealed for it, and the binding still holds.
     */
    private suspend fun dmCleared(dm: DmPhotoBinding, chatId: ChatId, photo: UploadedPhoto): Result<Unit> {
        if (dm.chatId != chatId) return Result.failure(DmPhotoRefused("Bound to another DM"))
        if (dm.mustSeal && photo.sealedFor != dm.chatId) return Result.failure(DmPhotoRefused("Not sealed for the DM"))
        return outgoing.dmPhotoCleared(dm)
    }

    /**
     * The binding [record] was queued with, or null for an ordinary photo. A row with only part of
     * one keeps an empty id in the missing place, which no account or member matches, so it is
     * refused rather than sent unbound.
     */
    private fun dmBinding(record: PendingMediaRecord): DmPhotoBinding? {
        if (record.dmOwnerHex == null && record.dmRecipientHex == null) return null
        return DmPhotoBinding(
            owner = record.dmOwnerHex?.let { unhex(it).toList() }.orEmpty(),
            recipient = record.dmRecipientHex?.let { unhex(it).toList() }.orEmpty(),
            chatId = mapper.chatIdFromHex(record.chatIdHex),
            // Before storage this marks a photo that must be sealed; after, that it was sealed.
            mustSeal = record.sealedForHex != null,
            rosterProof = record.dmRosterProofHex?.let { ChatId(unhex(it)) },
        )
    }

    /** Drops the queue entry of a sent photo, keeping its image cached under the stored blob. */
    private suspend fun finishSent(record: PendingMediaRecord, photo: UploadedPhoto) {
        discard(record, keepAs = ChatPhoto.cacheKeyOf(photo.blobId))
        // A photo uploaded while it sat in the composer confirms before Room has drawn its row,
        // so the bar would fade out unseen. Hold it until the row has been on screen.
        val hold = SENDING_VISIBLE_MILLIS - (now() - record.createdAt)
        scope.launch {
            delay(hold)
            stages.update { it + (record.clientIdHex to Stage.Sent) }
        }
    }

    /** Finishes a failed photo whose row its echo has since sent, unless a retry has it. */
    private suspend fun finishSentAfterFailure(hex: String) {
        if (!synchronized(inFlight) { inFlight.add(hex) }) return
        try {
            if (stages.value[hex] !is Stage.Failed) return
            pendingMedia.get(hex)?.let { record ->
                discard(record, keepAs = record.storedBlobIdHex?.let { ChatPhoto.cacheKeyOf(BlobId(unhex(it))) })
            }
            stages.update { it + (hex to Stage.Sent) }
        } finally {
            synchronized(inFlight) { inFlight.remove(hex) }
        }
    }

    private suspend fun fail(
        chatId: ChatId,
        clientMessageId: ClientMessageId,
        hex: String,
        retryable: Boolean,
        discard: PendingMediaRecord?,
        denied: Boolean = false,
    ) {
        if (denied) {
            messageDataSource.denyPending(chatId, clientMessageId)
        } else {
            messageDataSource.failPending(chatId, clientMessageId)
        }
        stages.update { it + (hex to Stage.Failed(retryable, chatId)) }
        // A terminal failure has nothing a retry could resend, so the queue entry and the file go.
        if (discard != null) discard(discard)
    }

    private suspend fun recordStored(hex: String, photo: UploadedPhoto) {
        pendingMedia.markStored(
            clientIdHex = hex,
            blobIdHex = hex(photo.blobId.bytes),
            sealedForHex = photo.sealedFor?.let { hex(it.bytes) },
            sizeBytes = photo.sizeBytes,
            blurhash = photo.blurhash,
        )
    }

    private suspend fun discard(record: PendingMediaRecord, keepAs: String? = null) {
        pendingMedia.delete(record.clientIdHex)
        uploads.remove(chipId(record), keepAs)
    }

    // endregion

    // region content

    private fun track(record: PendingMediaRecord) {
        val chip = chipId(record)
        uploads.restore(
            id = chip,
            chatId = mapper.chatIdFromHex(record.chatIdHex),
            fileName = record.fileName,
            width = record.width,
            height = record.height,
            blurhash = record.blurhash,
            requireSealing = record.sealedForHex != null,
            dm = dmBinding(record),
            stored = record.storedBlobIdHex?.let { blob ->
                UploadedPhoto(
                    blobId = BlobId(unhex(blob)),
                    width = record.width,
                    height = record.height,
                    blurhash = record.blurhash,
                    sizeBytes = record.sizeBytes ?: 0,
                    sealedFor = record.sealedForHex?.let { ChatId(unhex(it)) },
                )
            },
        )
        chips.update { it + (record.clientIdHex to chip) }
    }

    /**
     * The optimistic row's content: one ORIGINAL rendition with an empty blob id, since none is
     * known yet, and the local file as its URL for the bubble to draw.
     */
    private fun localContent(caption: String?, replyTo: Long?, width: Int, height: Int, uri: String): List<MessageContent> =
        wrap(
            replyTo,
            MessageContent.Media(
                items = listOf(
                    MediaItem(
                        listOf(
                            MediaItemRendition(
                                role = MediaItemRendition.Role.ORIGINAL,
                                blobId = BlobId(ByteArray(0)),
                                blob = BlobMetadata(
                                    mimeType = JPEG,
                                    sizeBytes = 0,
                                    downloadUrl = uri,
                                    image = ImageMetadata(width, height, ""),
                                ),
                            ),
                        ),
                    ),
                ),
                caption = caption?.let { MessageContent.Text(it) },
            ),
        )

    /** What goes to the server. */
    private fun sentContent(record: PendingMediaRecord, photo: UploadedPhoto): List<MessageContent> =
        wrap(
            record.replyToMessageId,
            MessageContent.Media(
                items = listOf(photo.toMediaItem()),
                caption = record.caption?.let { MessageContent.Text(it) },
            ),
        )

    private fun wrap(replyTo: Long?, media: MessageContent.Media): List<MessageContent> =
        listOf(replyTo?.let { MessageContent.Reply(it, listOf(media)) } ?: media)

    private fun ChatMessage.carries(blobIdHex: String): Boolean = content.any { c ->
        val media = (c as? MessageContent.Reply)?.content?.filterIsInstance<MessageContent.Media>()
            ?: listOfNotNull(c as? MessageContent.Media)
        media.any { m -> m.items.any { item -> item.renditions.any { hex(it.blobId.bytes) == blobIdHex } } }
    }

    private fun fileName(chip: String) = "$chip.jpg"
    private fun chipId(record: PendingMediaRecord) = record.fileName.removeSuffix(".jpg")
    private fun fileUri(chip: String) = "file://" + uploads.file(fileName(chip)).absolutePath
    private fun hex(id: ClientMessageId) = hex(id.bytes)
    private fun hex(bytes: ByteArray) = bytes.toList().hexEncodedString()
    private fun unhex(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // endregion

    internal companion object {
        private const val TAG = "MediaSendDelegate"
        private const val JPEG = "image/jpeg"

        /** How far back a launch looks for the message a queued photo may already have become. */
        private const val RECENT_WINDOW = 50

        /** How long a sent photo's progress bar stays up, counted from when its row was inserted. */
        internal const val SENDING_VISIBLE_MILLIS = 800L
    }
}
