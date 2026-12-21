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
import kotlin.test.assertTrue

/**
 * Covers the v56 upgrade adding the first-DM binding columns to `pending_media`. A photo queued
 * before the upgrade has to survive it, unbound, so it resumes as the ordinary upload it was.
 */
@RunWith(RobolectricTestRunner::class)
class PendingMediaDmMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** A v55 file built from the exported schema, as an install upgrading to v56 has it. */
    private fun createV55(file: File): SupportSQLiteDatabase {
        val schema = JSONObject(
            File("schemas/com.flipcash.app.persistence.FlipcashDatabase/55.json").readText()
        ).getJSONObject("database")
        val callback = object : SupportSQLiteOpenHelper.Callback(55) {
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
    fun `upgrading to 56 keeps a queued photo and leaves it unbound`() {
        val file = File(context.cacheDir, "pending-media-dm-migration.db")
        try {
            createV55(file).apply {
                execSQL(
                    "INSERT INTO pending_media (client_id_hex, chat_id_hex, file_name, caption, reply_to_message_id, " +
                        "stored_blob_id_hex, sealed_for_hex, width, height, blurhash, size_bytes, created_at) " +
                        "VALUES ('c1', 'aa', 'chip.jpg', NULL, NULL, NULL, 'aa', 10, 20, NULL, NULL, 7)"
                )
                close()
            }

            val room = Room.databaseBuilder(context, FlipcashDatabase::class.java, file.path)
                .addCallback(ChatPartialIndexes.Callback)
                .allowMainThreadQueries()
                .build()
            val db = room.openHelper.writableDatabase

            assertEquals(56, db.version)
            db.query(
                "SELECT file_name, sealed_for_hex, dm_owner_hex, dm_recipient_hex, dm_roster_proof_hex " +
                    "FROM pending_media WHERE client_id_hex = 'c1'"
            ).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("chip.jpg", row.getString(0))
                assertEquals("aa", row.getString(1))
                assertTrue(row.isNull(2))
                assertTrue(row.isNull(3))
                assertTrue(row.isNull(4))
            }
            room.close()
        } finally {
            context.deleteDatabase(file.path)
        }
    }
}
