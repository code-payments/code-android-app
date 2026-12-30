package com.flipcash.app.persistence.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.flipcash.app.persistence.entities.TokenEntity
import com.flipcash.app.persistence.entities.TokenValuationEntity
import com.flipcash.app.persistence.entities.TokenWithBalanceRelation
import kotlinx.coroutines.flow.Flow

@Dao
interface TokenDao {

    // region Token metadata

    @Query("SELECT * FROM tokens WHERE address = :address")
    suspend fun getByMint(address: String): TokenEntity?

    @Query("SELECT * FROM tokens")
    suspend fun getAll(): List<TokenEntity>

    @Query("SELECT * FROM tokens")
    fun observeAll(): Flow<List<TokenEntity>>

    /**
     * Inserts [tokens], or updates the row of a token that is already there in place.
     *
     * It does not replace the row: deleting the old row would delete the token's balance and its
     * social links with it ([TokenValuationEntity] and the links' foreign keys cascade), so a
     * metadata-only refresh would leave a held token with no balance.
     */
    @Upsert
    suspend fun upsertTokens(vararg tokens: TokenEntity)

    @Query("DELETE FROM tokens")
    suspend fun clearTokens()

    // endregion

    // region Balances

    @Query("SELECT * FROM token_valuation WHERE token_address = :address")
    suspend fun getBalance(address: String): TokenValuationEntity?

    @Query("SELECT * FROM token_valuation")
    suspend fun getAllBalances(): List<TokenValuationEntity>

    @Query("SELECT * FROM token_valuation")
    fun observeBalances(): Flow<List<TokenValuationEntity>>

    @Transaction
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBalances(vararg balances: TokenValuationEntity)

    /**
     * [upsertTokens] and [upsertBalances] in one write, unless [stillWanted] says no once that
     * write holds the database.
     *
     * For two writers that can arrive in either order when only the later one's rows should stay.
     * Room runs one write transaction at a time, so a writer [stillWanted] lets through has
     * written before the other gets its turn, and one it turns away writes nothing.
     *
     * The token rows are held back along with the balances, so a writer that was turned away
     * leaves neither its metadata nor its balances behind a later writer's.
     */
    @Transaction
    suspend fun upsertTokensWithBalancesIf(
        tokens: List<TokenEntity>,
        balances: List<TokenValuationEntity>,
        stillWanted: () -> Boolean,
    ) {
        if (!stillWanted()) return
        upsertTokens(*tokens.toTypedArray())
        upsertBalances(*balances.toTypedArray())
    }

    @Query("DELETE FROM token_valuation")
    suspend fun clearBalances()

    // endregion

    // region Combined token + balance

    @Transaction
    @Query("SELECT * FROM tokens")
    suspend fun getTokensWithBalances(): List<TokenWithBalanceRelation>

    @Transaction
    @Query("SELECT * FROM tokens")
    fun observeTokensWithBalances(): Flow<List<TokenWithBalanceRelation>>

    // endregion

    @Transaction
    suspend fun clearAll() {
        clearTokens()
        clearBalances()
    }
}