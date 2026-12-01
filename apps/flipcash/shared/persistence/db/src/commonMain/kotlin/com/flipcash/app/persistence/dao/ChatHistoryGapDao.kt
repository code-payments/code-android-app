package com.flipcash.app.persistence.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flipcash.app.persistence.entities.ChatHistoryGapEntity

@Dao
interface ChatHistoryGapDao {

    @Query("SELECT * FROM chat_history_gap WHERE chat_id_hex = :chatIdHex")
    suspend fun get(chatIdHex: String): ChatHistoryGapEntity?

    @Upsert
    suspend fun upsert(gap: ChatHistoryGapEntity)

    @Query("DELETE FROM chat_history_gap WHERE chat_id_hex = :chatIdHex")
    suspend fun delete(chatIdHex: String)

    @Query("DELETE FROM chat_history_gap")
    suspend fun deleteAll()
}
