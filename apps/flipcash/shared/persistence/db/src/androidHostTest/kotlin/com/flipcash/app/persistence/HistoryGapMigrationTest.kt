package com.flipcash.app.persistence

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals

/**
 * Covers the v55 upgrade adding the `chat_history_gap` table. It arrives as an AutoMigration, so the
 * stored transcript survives: a destructive rebuild would drop every message the gap is there to
 * protect.
 */
@RunWith(RobolectricTestRunner::class)
class HistoryGapMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** A v54 file built from the exported schema, as an install upgrading to v55 has it. */
    private fun createV54(file: File): SupportSQLiteDatabase {
        val schema = JSONObject(
            File("schemas/com.flipcash.app.persistence.FlipcashDatabase/54.json").readText()
        ).getJSONObject("database")
        val callback = object : SupportSQLiteOpenHelper.Callback(54) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices") ?: continue
                    for (j in 0 until indices.length()) {
                        db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(file.path)
            .callback(callback)
            .build()
        return FrameworkSQLiteOpenHelperFactory().create(config).writableDatabase
    }

    private fun SupportSQLiteDatabase.long(sql: String): Long =
        query(sql).use { it.moveToFirst(); it.getLong(0) }

    @Test
    fun `upgrading to 55 keeps stored messages and adds an empty history gap table`() {
        val file = File(context.cacheDir, "history-gap-migration.db")
        try {
            createV54(file).apply {
                execSQL(
                    "INSERT INTO chat_metadata (chat_id_hex, chat_type, last_activity_epoch_ms, latest_event_sequence) " +
                        "VALUES ('aa', 'GROUP', 1, 40)"
                )
                for (id in 1..40) {
                    execSQL(
                        "INSERT INTO chat_messages (chat_id_hex, message_id, timestamp_epoch_ms, unread_seq, event_sequence) " +
                            "VALUES ('aa', $id, $id, $id, $id)"
                    )
                }
                close()
            }

            // Opening through Room runs the real auto-migration.
            val room = Room.databaseBuilder(context, FlipcashDatabase::class.java, file.path)
                .addCallback(ChatPartialIndexes.Callback)
                .allowMainThreadQueries()
                .build()
            val db = room.openHelper.writableDatabase

            assertEquals(55, db.version)
            assertEquals(40L, db.long("SELECT COUNT(*) FROM chat_messages WHERE chat_id_hex = 'aa'"))
            assertEquals(40L, db.long("SELECT latest_event_sequence FROM chat_metadata WHERE chat_id_hex = 'aa'"))
            assertEquals(0L, db.long("SELECT COUNT(*) FROM chat_history_gap"))
            room.close()
        } finally {
            context.deleteDatabase(file.path)
        }
    }
}
