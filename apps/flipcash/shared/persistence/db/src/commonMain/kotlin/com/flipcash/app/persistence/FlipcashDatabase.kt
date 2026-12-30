package com.flipcash.app.persistence

import androidx.room.AutoMigration
import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.DeleteColumn
import androidx.room.DeleteTable
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import androidx.room.migration.AutoMigrationSpec
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.flipcash.app.persistence.converters.ChatTypeConverters
import com.flipcash.app.persistence.converters.TokenTypeConverters
import com.flipcash.app.persistence.dao.BlockedUserDao
import com.flipcash.app.persistence.dao.ChatArchiveDao
import com.flipcash.app.persistence.dao.ChatMarkedUnreadDao
import com.flipcash.app.persistence.dao.ChatDraftDao
import com.flipcash.app.persistence.dao.ChatHistoryGapDao
import com.flipcash.app.persistence.dao.ChatMemberDao
import com.flipcash.app.persistence.dao.ChatMessageDao
import com.flipcash.app.persistence.dao.ChatMetadataDao
import com.flipcash.app.persistence.dao.ContactDao
import com.flipcash.app.persistence.dao.CurrencyCreatorDraftDao
import com.flipcash.app.persistence.dao.LinkPreviewDao
import com.flipcash.app.persistence.dao.MessageDao
import com.flipcash.app.persistence.dao.GroupKeyEnvelopeDao
import com.flipcash.app.persistence.dao.PaymentRequestDao
import com.flipcash.app.persistence.dao.PendingMediaDao
import com.flipcash.app.persistence.dao.TokenDao
import com.flipcash.app.persistence.dao.UserProfileDao
import com.flipcash.app.persistence.entities.BlockedUserEntity
import com.flipcash.app.persistence.entities.ChatArchiveEntity
import com.flipcash.app.persistence.entities.ChatMarkedUnreadEntity
import com.flipcash.app.persistence.entities.ChatDraftEntity
import com.flipcash.app.persistence.entities.ChatHistoryGapEntity
import com.flipcash.app.persistence.entities.ChatMemberEntity
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.entities.ContactMappingEntity
import com.flipcash.app.persistence.entities.ContactSyncStateEntity
import com.flipcash.app.persistence.entities.CurrencyCreatorDraftEntity
import com.flipcash.app.persistence.entities.LinkPreviewEntity
import com.flipcash.app.persistence.entities.MessageEntity
import com.flipcash.app.persistence.entities.GroupKeyEnvelopeEntity
import com.flipcash.app.persistence.entities.PaymentRequestEntity
import com.flipcash.app.persistence.entities.PendingMediaEntity
import com.flipcash.app.persistence.entities.SocialLinkEntity
import com.flipcash.app.persistence.entities.TokenEntity
import com.flipcash.app.persistence.entities.TokenValuationEntity
import com.flipcash.app.persistence.entities.UserProfileEntity
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import com.getcode.vendor.Base58
import com.getcode.utils.subByteArray
import kotlin.jvm.Synchronized

@Database(
    entities = [
        MessageEntity::class,
        TokenEntity::class,
        SocialLinkEntity::class,
        TokenValuationEntity::class,
        CurrencyCreatorDraftEntity::class,
        ContactSyncStateEntity::class,
        ContactMappingEntity::class,
        ChatMetadataEntity::class,
        ChatMessageEntity::class,
        ChatMemberEntity::class,
        ChatDraftEntity::class,
        ChatArchiveEntity::class,
        ChatMarkedUnreadEntity::class,
        BlockedUserEntity::class,
        UserProfileEntity::class,
        LinkPreviewEntity::class,
        PendingMediaEntity::class,
        PaymentRequestEntity::class,
        GroupKeyEnvelopeEntity::class,
        ChatHistoryGapEntity::class,
    ],
    autoMigrations = [
        AutoMigration(from = 1, to = 2, spec = FlipcashDatabase.Migration1To2::class),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4, spec = FlipcashDatabase.Migration3To4::class),
        AutoMigration(from = 4, to = 5, spec = FlipcashDatabase.Migration4To5::class),
        AutoMigration(from = 5, to = 6, spec = FlipcashDatabase.Migration5To6::class),
        AutoMigration(from = 6, to = 7, spec = FlipcashDatabase.Migration6To7::class),
        AutoMigration(from = 7, to = 8, spec = FlipcashDatabase.Migration7To8::class),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10, spec = FlipcashDatabase.Migration9To10::class),
        AutoMigration(from = 10, to = 11, spec = FlipcashDatabase.Migration10To11::class),
        AutoMigration(from = 11, to = 12),
        AutoMigration(from = 12, to = 13, spec = FlipcashDatabase.Migration12To13::class),
        AutoMigration(from = 13, to = 14),
        AutoMigration(from = 14, to = 15),
        AutoMigration(from = 15, to = 16),
        AutoMigration(from = 16, to = 17),
        AutoMigration(from = 17, to = 18),
        AutoMigration(from = 18, to = 19),
        AutoMigration(from = 19, to = 20),
        AutoMigration(from = 20, to = 21),
        AutoMigration(from = 21, to = 22),
        AutoMigration(from = 22, to = 23, spec = FlipcashDatabase.Migration22To23::class),
        AutoMigration(from = 23, to = 24),
        AutoMigration(from = 24, to = 25),
        // 25 -> 26 is a manual migration (MIGRATION_25_26): it normalizes the
        // per-row user_profile_json blob into the shared user_profiles table, which
        // needs data movement an AutoMigration can't express.
        AutoMigration(from = 26, to = 27), // messages.text_substitutions (nullable)
        AutoMigration(from = 27, to = 28), // tokens.market_cap_metrics (nullable)
        AutoMigration(from = 28, to = 29, spec = FlipcashDatabase.Migration28To29::class),
        AutoMigration(from = 29, to = 30), // chat_metadata.analytics_counted_through
        AutoMigration(from = 30, to = 31), // user_profiles.username (nullable)
        AutoMigration(from = 31, to = 32, spec = FlipcashDatabase.Migration31To32::class),
        AutoMigration(from = 32, to = 33), // chat_messages index on (chat_id_hex, timestamp_epoch_ms)
        AutoMigration(from = 33, to = 34), // chat_metadata group columns: title, picture, roster, rules, membership
        AutoMigration(from = 34, to = 35), // chat_metadata viewer state: mute deadline, forever flag, version
        // The chat_draft table. It has to arrive as an AutoMigration rather than on the
        // fallbackToDestructiveMigration() below: a draft is the one row in this database that
        // cannot be re-fetched, so a version bump that dropped the file would delete the
        // half-written messages this table exists to keep.
        AutoMigration(from = 35, to = 36), // chat_draft table
        AutoMigration(from = 36, to = 37, spec = FlipcashDatabase.Migration36To37::class),
        AutoMigration(from = 37, to = 38), // chat_metadata.creator_hex (nullable), use_e2ee (default 0)
        AutoMigration(from = 38, to = 39), // link_previews table
        AutoMigration(from = 39, to = 40, spec = FlipcashDatabase.Migration39To40::class),
        // The chat_archive table. An AutoMigration rather than the fallbackToDestructiveMigration()
        // below, for the same reason as chat_draft: an archive set cannot be re-fetched.
        AutoMigration(from = 40, to = 41), // chat_archive table
        AutoMigration(from = 41, to = 42), // chat_metadata.description (nullable)
        // The pending_media table, an AutoMigration for the same reason as chat_draft: an entry
        // dropped by the destructive fallback is a photo the viewer queued and never sent.
        AutoMigration(from = 42, to = 43), // pending_media table
        AutoMigration(from = 43, to = 44), // chat_metadata.cover_picture_json (nullable)
        AutoMigration(from = 44, to = 45), // chat_metadata.is_private (default 0)
        AutoMigration(from = 45, to = 46, spec = FlipcashDatabase.Migration45To46::class), // chat_metadata.can_invite (default 0)
        // chat_metadata moderation: can_silence, can_ban (default 0), silence_until_epoch_ms
        // (nullable), silence_forever (default 0)
        AutoMigration(from = 46, to = 47),
        // chat_metadata pin summary: pin_count, pin_version (default 0), latest_pin (nullable blob)
        AutoMigration(from = 47, to = 48),
        // The payment_requests table. An AutoMigration rather than the destructive fallback, like
        // the other tables here, so a version bump never drops the stored requests.
        AutoMigration(from = 48, to = 49), // payment_requests table
        // The group_key_envelopes table: wrapped chat keys, so a private group opens offline. An
        // AutoMigration for the same reason as payment_requests.
        AutoMigration(from = 49, to = 50), // group_key_envelopes table
        AutoMigration(from = 50, to = 51, spec = FlipcashDatabase.Migration50To51::class), // chat_metadata.can_pin (default 0)
        // The chat_marked_unread table, an AutoMigration for the same reason as chat_archive: a
        // mark cannot be re-fetched until the server stores it.
        AutoMigration(from = 51, to = 52), // chat_marked_unread table
        AutoMigration(from = 52, to = 53, spec = FlipcashDatabase.Migration52To53::class), // chat_messages launch-scan partial indexes
        // chat_metadata.archived_at_epoch_ms (nullable), the server's archive; chat_archive.archived
        // (default 1), so the local archive stored before this version becomes archives to upload.
        AutoMigration(from = 53, to = 54, spec = FlipcashDatabase.Migration53To54::class),
        // The chat_history_gap table, an AutoMigration so the upgrade keeps the stored transcript
        // the gap describes.
        AutoMigration(from = 54, to = 55), // chat_history_gap table
        AutoMigration(from = 55, to = 56), // pending_media first-DM binding columns (nullable)
    ],
    version = 56,
)
@TypeConverters(TokenTypeConverters::class, ChatTypeConverters::class)
@ConstructedBy(FlipcashDatabaseConstructor::class)
abstract class FlipcashDatabase : RoomDatabase() {

    /**
     * Set just before this database is closed, by [init] for the database that follows it or by
     * [closeDb]. [init] closes this one before it has built the next, and [getInstance] answers
     * this one until then, so a holder that compares against [getInstance] alone takes a closed
     * database for the open one.
     */
    @kotlin.concurrent.Volatile
    var retired: Boolean = false
        private set

    /** The file this database was opened from, which names the account whose entropy opened it. */
    @kotlin.concurrent.Volatile
    var fileName: String = ""
        private set

    abstract fun messageDao(): MessageDao
    abstract fun tokenDao(): TokenDao
    abstract fun currencyCreatorDraftDao(): CurrencyCreatorDraftDao
    abstract fun contactDao(): ContactDao
    abstract fun chatMetadataDao(): ChatMetadataDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun chatMemberDao(): ChatMemberDao
    abstract fun chatDraftDao(): ChatDraftDao
    abstract fun chatArchiveDao(): ChatArchiveDao

    abstract fun chatMarkedUnreadDao(): ChatMarkedUnreadDao
    abstract fun blockedUserDao(): BlockedUserDao
    abstract fun userProfileDao(): UserProfileDao
    abstract fun linkPreviewDao(): LinkPreviewDao
    abstract fun pendingMediaDao(): PendingMediaDao
    abstract fun paymentRequestDao(): PaymentRequestDao
    abstract fun groupKeyEnvelopeDao(): GroupKeyEnvelopeDao
    abstract fun chatHistoryGapDao(): ChatHistoryGapDao

    class Migration1To2 : Migration(1, 2), AutoMigrationSpec {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM messages")
        }
    }

    class Migration3To4 : Migration(3, 4), AutoMigrationSpec {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM pool_metadata")
            connection.execSQL("DELETE FROM pool_bet_metadata")
        }
    }

    class Migration4To5 : Migration(4, 5), AutoMigrationSpec {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM pool_metadata")
            connection.execSQL("DELETE FROM pool_bet_metadata")
        }
    }

    @DeleteColumn.Entries(
        DeleteColumn(
            tableName = "pool_metadata",
            columnName = "rendezvousSeed"
        ),
        DeleteColumn(
            tableName = "pool_metadata",
            columnName = "didBet"
        ),
        DeleteColumn(
            tableName = "pool_metadata",
            columnName = "didWin"
        ),
    )
    class Migration5To6 : Migration(5, 6), AutoMigrationSpec {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM pool_metadata")
            connection.execSQL("DELETE FROM pool_bet_metadata")
        }
    }

    class Migration6To7 : Migration(6, 7), AutoMigrationSpec {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM messages")
        }
    }

    class Migration7To8 : Migration(7, 8), AutoMigrationSpec {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM messages")
        }
    }

    class Migration9To10 : Migration(9, 10), AutoMigrationSpec {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM messages")
        }
    }

    @DeleteTable.Entries(
        DeleteTable(tableName = "pool_metadata"),
        DeleteTable(tableName = "pool_bet_metadata"),
        DeleteTable(tableName = "pool_rendezvous_keys")
    )
    class Migration10To11 : Migration(10, 11), AutoMigrationSpec

    class Migration12To13 : Migration(12, 13), AutoMigrationSpec {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM tokens")
            connection.execSQL("DELETE FROM token_valuation")
        }
    }

    // Data-only migration: the chat.v1.ChatType proto enum renamed DM -> CONTACT_DM
    // (and added TIP_DM), and chat_type is persisted as the domain enum's name. There
    // is no schema change, so this rides the auto migration and rewrites existing rows
    // in onPostMigrate so they keep resolving after the rename instead of falling
    // through to UNKNOWN.
    class Migration22To23 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL("UPDATE chat_metadata SET chat_type = 'CONTACT_DM' WHERE chat_type = 'DM'")
        }
    }

    /**
     * Data-only migration: swap ("Converted") notifications cached before multi-mint amounts were
     * mapped carry NULL financials — no amount, rate, or mint — because a swap leaves
     * `payment_amount` unset and puts its amounts in `additional_metadata`. Those rows can't be
     * repaired in place (the data was never persisted) and they can't be re-fetched either:
     * `ActivityFeedCoordinator.fetchSinceLatest` only ever walks *forward* from the newest cached
     * id, so anything already cached is never requested again.
     *
     * Clearing the cache is the repair. The next sync sees an empty table, falls into its
     * descending re-seed, and re-fetches the recent feed from scratch; paging refills older
     * history on demand.
     *
     * Every migration here takes the [SQLiteConnection] overload: the `SupportSQLiteDatabase` one
     * only fires when Room is built without a driver, and the desktop build sets one.
     */
    class Migration28To29 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM messages")
        }
    }

    /**
     * Adds `chat_messages.is_deleted` and backfills it for rows cached before the column existed.
     *
     * The flag is written from the domain content at map time, so only pre-existing rows need the
     * one-shot repair, and the serialized discriminator is the only evidence they carry. A text
     * message quoting that literal string would be misread as a tombstone here — a preview
     * falling back one message, and only until the server resends the row. That is the reason the
     * flag is a column at all rather than this match being the permanent query.
     */
    class Migration31To32 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL(BACKFILL_TOMBSTONES)
        }

        companion object {
            const val BACKFILL_TOMBSTONES =
                "UPDATE chat_messages SET is_deleted = 1 WHERE content_json LIKE '%\"type\":\"deleted\"%'"
        }
    }

    /**
     * Re-arms the viewer-state gate so the new `can_edit` column can actually be filled.
     *
     * The column arrives as 0 on every existing row, and [ChatMetadataDao.updateViewerStateIfNewer]
     * writes only when the incoming version beats the stored one. A chat whose viewer state has
     * not otherwise changed reports the version it already reported, so the first fetch after this
     * migration would be dropped and the grant would stay 0 until something unrelated moved the
     * version — the Edit affordance missing on every chat that existed before the upgrade.
     *
     * Zeroing the stored version lets that next fetch win. Nothing is lost: every column the gate
     * guards is server-owned and re-sent by the same fetch. The mute columns are deliberately left
     * alone, so a muted chat reads as muted until that fetch confirms it rather than flickering
     * unmuted in between.
     */
    class Migration36To37 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL(REARM_VIEWER_STATE)
        }

        companion object {
            const val REARM_VIEWER_STATE = "UPDATE chat_metadata SET viewer_state_version = 0"
        }
    }

    /**
     * Re-arms the viewer-state gate for the new `can_invite` column, for the reason
     * [Migration36To37] gives for `can_edit`: without it a host's invite entry points stay hidden
     * on every private group created before the upgrade until its viewer state version moves.
     */
    class Migration45To46 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL(Migration36To37.REARM_VIEWER_STATE)
        }
    }

    /**
     * Re-arms the viewer-state gate for the new `can_pin` column, for the reason [Migration36To37]
     * gives for `can_edit`: without it Pin stays missing from the message menu on every chat stored
     * before the upgrade until its viewer state version moves.
     */
    class Migration50To51 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL(Migration36To37.REARM_VIEWER_STATE)
        }
    }

    /**
     * Re-arms the viewer-state gate for the new `archived_at_epoch_ms` column, for the reason
     * [Migration36To37] gives for `can_edit`: without it a chat archived on another device before
     * the upgrade stays in the inbox until its viewer state version moves.
     */
    class Migration53To54 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL(Migration36To37.REARM_VIEWER_STATE)
        }
    }

    /**
     * Makes the three launch-scan indexes the auto-migration just created partial. See
     * [ChatPartialIndexes].
     */
    class Migration52To53 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            ChatPartialIndexes.ensure(connection)
        }
    }

    /**
     * Adds `chat_messages.ciphertext_json` and `encryption_state`. A row stored before this version
     * with encrypted content was never opened, so it's marked for opening with its ciphertext
     * copied across, the same as a row whose key fetch failed.
     */
    class Migration39To40 : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL(MARK_ENCRYPTED_FOR_OPENING)
        }

        companion object {
            const val MARK_ENCRYPTED_FOR_OPENING =
                "UPDATE chat_messages SET encryption_state = 'KEY_PENDING', ciphertext_json = content_json " +
                    "WHERE content_json LIKE '[{\"type\":\"encrypted\"%'"
        }
    }

    companion object {

        /**
         * Normalizes the profile cache. Before v26 the full profile was serialized as
         * `user_profile_json` and duplicated onto every `chat_members` row (one per
         * membership) and onto `blocked_users`. v26 collapses it into a single
         * `user_profiles` table keyed by `user_id_hex`, joined back via `@Relation`.
         *
         * The blob can't be decomposed into columns in SQL, so each user's blob is staged
         * verbatim into `user_profiles.pending_migration_json` (one row per user; the full
         * chat blob is preferred over the name+avatar-only blocked blob via `INSERT OR
         * IGNORE`). A one-shot Kotlin backfill ([backfillMigratedProfiles]) decomposes it
         * afterwards, and reads fall back to the staged blob until it runs.
         *
         * Column drops use table-recreate (not `ALTER TABLE ... DROP COLUMN`) for
         * compatibility with the minSdk-29 SQLite build.
         */
        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(connection: SQLiteConnection) {
                // 1. New normalized table. Column set must match UserProfileEntity so
                //    Room's post-migration schema validation passes.
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `user_profiles` (" +
                        "`user_id_hex` TEXT NOT NULL, " +
                        "`display_name` TEXT NOT NULL, " +
                        "`phone_value` TEXT, " +
                        "`phone_verified` INTEGER, " +
                        "`email_value` TEXT, " +
                        "`email_verified` INTEGER, " +
                        "`social_accounts_json` TEXT, " +
                        "`profile_picture_json` TEXT, " +
                        "`pending_migration_json` TEXT, " +
                        "PRIMARY KEY(`user_id_hex`))"
                )

                // 2. Stage each user's legacy blob (one row per user). chat_members holds
                //    the full profile, so insert it first; blocked_users (name+avatar only)
                //    fills in users not in any chat. display_name is a placeholder until
                //    the backfill parses the blob.
                connection.execSQL(
                    "INSERT OR IGNORE INTO user_profiles (user_id_hex, display_name, pending_migration_json) " +
                        "SELECT user_id_hex, '', user_profile_json FROM chat_members " +
                        "WHERE user_profile_json IS NOT NULL"
                )
                connection.execSQL(
                    "INSERT OR IGNORE INTO user_profiles (user_id_hex, display_name, pending_migration_json) " +
                        "SELECT user_id_hex, '', user_profile_json FROM blocked_users " +
                        "WHERE user_profile_json IS NOT NULL"
                )

                // 3. Drop the duplicated blob column from chat_members via table-recreate.
                connection.execSQL(
                    "CREATE TABLE `chat_members_new` (" +
                        "`chat_id_hex` TEXT NOT NULL, " +
                        "`user_id_hex` TEXT NOT NULL, " +
                        "`pointers_json` TEXT, " +
                        "PRIMARY KEY(`chat_id_hex`, `user_id_hex`))"
                )
                connection.execSQL(
                    "INSERT INTO `chat_members_new` (chat_id_hex, user_id_hex, pointers_json) " +
                        "SELECT chat_id_hex, user_id_hex, pointers_json FROM chat_members"
                )
                connection.execSQL("DROP TABLE chat_members")
                connection.execSQL("ALTER TABLE chat_members_new RENAME TO chat_members")

                // 4. Same for blocked_users.
                connection.execSQL(
                    "CREATE TABLE `blocked_users_new` (" +
                        "`user_id_hex` TEXT NOT NULL, " +
                        "`blocked_at_epoch_ms` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`user_id_hex`))"
                )
                connection.execSQL(
                    "INSERT INTO `blocked_users_new` (user_id_hex, blocked_at_epoch_ms) " +
                        "SELECT user_id_hex, blocked_at_epoch_ms FROM blocked_users"
                )
                connection.execSQL("DROP TABLE blocked_users")
                connection.execSQL("ALTER TABLE blocked_users_new RENAME TO blocked_users")
            }
        }

        // Reactive mirror of [instance] so consumers can observe the DB becoming available/torn down
        // (the per-user DB is created on login, after singletons build their flow graphs) instead of
        // polling. Kept in lockstep with [instance] in init()/closeDb().
        private val instanceState = MutableStateFlow<FlipcashDatabase?>(null)
        fun observeInstance(): StateFlow<FlipcashDatabase?> = instanceState.asStateFlow()

        private var instance: FlipcashDatabase? = null
            set(value) {
                field = value
                instanceState.value = value
            }
        fun requireInstance() = requireNotNull(instance)
        fun getInstance(): FlipcashDatabase? = instance
        private var dbName: String = ""

        /** The file the account with [entropyB64] opens: what [FlipcashDatabase.fileName] reports. */
        fun fileNameFor(entropyB64: String): String =
            "$dbNamePrefix-${Base58.encode(entropyB64.toByteArray().subByteArray(0, 6))}.db"

        private const val dbNamePrefix = "fcash_database"

        /**
         * Opens the per-account database. [builder] creates the platform's Room builder for the file
         * name; the Android and desktop `init` overloads supply it.
         */
        @Synchronized
        fun init(entropyB64: String, builder: (name: String) -> RoomDatabase.Builder<FlipcashDatabase>) {
            val targetName = fileNameFor(entropyB64)

            // Same-user DB already built: don't tear down the existing instance.
            // A concurrent or soft re-login (e.g. app startup racing an FCM push
            // that also calls AuthManager.init) must not close the DB out from
            // under in-flight Room queries such as CashScreenViewModel's balance
            // Flow — doing so throws "connection pool has been closed". Key on the
            // DB name, not isOpen(): Room opens the file lazily, so the instance
            // can be live-but-not-yet-open in exactly this racy window.
            // closeDb() nulls `instance`, so a non-null instance here is current.
            if (instance != null && dbName == targetName) return

            trace("database init start", type = TraceType.Process)
            instance?.retired = true
            instance?.close()
            dbName = targetName

            instance =
                builder(dbName)
                    .addMigrations(MIGRATION_25_26)
                    .addCallback(ChatPartialIndexes.Callback)
                    .fallbackToDestructiveMigration(dropAllTables = false)
                    .build()
                    .also { it.fileName = targetName }

            trace("database init end", type = TraceType.Process)
        }

        @Synchronized
        fun closeDb() {
            if (instance != null) {
                instance?.retired = true
                instance?.close()
                instance = null
            }
        }
    }
}

// Room generates the actual for each target.
@Suppress("KotlinNoActualForExpect")
expect object FlipcashDatabaseConstructor : RoomDatabaseConstructor<FlipcashDatabase> {
    override fun initialize(): FlipcashDatabase
}
