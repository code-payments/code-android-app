package com.flipcash.app.persistence.sources

import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.entities.TokenValuationEntity
import com.flipcash.app.persistence.sources.mapper.tokens.EntityToTokenMapper
import com.flipcash.app.persistence.sources.mapper.tokens.RelationToTokenWithBalanceMapper
import com.flipcash.app.persistence.sources.mapper.tokens.TokenToEntityMapper
import com.flipcash.services.persistence.SingularDataSource
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TokenDataSource @Inject constructor(
    private val entityMapper: TokenToEntityMapper,
    private val domainMapper: EntityToTokenMapper,
    private val relationMapper: RelationToTokenWithBalanceMapper,
) : SingularDataSource<Mint, MintMetadata, List<MintMetadata>> {

    private val db: FlipcashDatabase?
        get() = FlipcashDatabase.getInstance()

    /**
     * The account database open now, held so that what is written through it goes there and
     * nowhere else. Null when none is open.
     *
     * [upsert], [upsertWithBalances] and [clear] look the open database up on every call. A write
     * that waited on the network first can therefore land in whichever account's database is open
     * when the answer comes. A caller writing for the account it started under pins before it
     * confirms that account is still signed in, then writes through the pin: once that account's
     * database has closed, the write throws instead of moving to the next account's.
     */
    fun pin(): Pinned? = db?.let { Pinned(it) }

    inner class Pinned internal constructor(private val db: FlipcashDatabase) {

        suspend fun upsert(tokens: List<MintMetadata>) {
            val entities = tokens.map { entityMapper.map(it) }
            db.tokenDao().upsertTokens(*entities.toTypedArray())
        }

        /**
         * Persists token metadata and balances from domain objects.
         * All entity mapping is handled internally.
         *
         * The token rows and the balances go in as one write. [stillWanted] is asked once that
         * write holds the database and before it changes anything, and neither is written unless
         * it says yes. A caller whose rows a later write of its own may already have replaced
         * passes the test for that.
         */
        suspend fun upsertWithBalances(
            updates: List<TokenWithBalance>,
            stillWanted: () -> Boolean = { true },
        ) {
            val tokenEntities = updates.map { entityMapper.map(it.token) }
            val balanceEntities = updates.map { update ->
                TokenValuationEntity(
                    tokenAddress = update.token.address.base58(),
                    balanceQuarks = update.balance.quarks,
                    costBasis = update.costBasis.decimalValue,
                )
            }
            db.tokenDao().upsertTokensWithBalancesIf(tokenEntities, balanceEntities, stillWanted)
        }

        suspend fun clear() {
            db.tokenDao().clearAll()
        }
    }

    // region SingularDataSource — Token Metadata

    override suspend fun getById(id: Mint): MintMetadata? {
        val entity = db?.tokenDao()?.getByMint(id.base58()) ?: return null
        return domainMapper.map(entity)
    }

    override suspend fun get(): List<MintMetadata> {
        val entities = db?.tokenDao()?.getAll() ?: return emptyList()
        return entities.map { domainMapper.map(it) }
    }

    override suspend fun upsert(value: List<MintMetadata>) {
        pin()?.upsert(value)
    }

    override suspend fun query(whereClause: String): List<MintMetadata> {
        return emptyList()
    }

    override suspend fun getMostRecent(): MintMetadata? = null

    override suspend fun clear() {
        pin()?.clear()
    }

    override fun observe(): Flow<List<MintMetadata>> {
        return db?.tokenDao()?.observeAll()
            ?.map { entities -> entities.map { domainMapper.map(it) } }
            ?: emptyFlow()
    }

    override fun observe(id: Mint): Flow<MintMetadata?> {
        return observe().map { tokens -> tokens.firstOrNull { it.address == id } }
    }

    // endregion

    // region Combined token + balance

    suspend fun getTokensWithBalances(): List<TokenWithBalance> {
        val relations = db?.tokenDao()?.getTokensWithBalances() ?: return emptyList()
        return relations.map { relationMapper.map(it) }
    }

    fun observeTokensWithBalances(): Flow<List<TokenWithBalance>> {
        return db?.tokenDao()?.observeTokensWithBalances()
            ?.map { relations -> relations.map { relationMapper.map(it) } }
            ?: emptyFlow()
    }

    /** Persists token metadata and balances to the database open now. See [Pinned.upsertWithBalances]. */
    suspend fun upsertWithBalances(updates: List<TokenWithBalance>) {
        pin()?.upsertWithBalances(updates)
    }

    // endregion
}