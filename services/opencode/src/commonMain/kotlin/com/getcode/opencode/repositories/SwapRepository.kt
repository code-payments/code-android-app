package com.getcode.opencode.repositories

import com.getcode.ed25519kmp.Ed25519.KeyPair
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.transactions.Swap
import com.getcode.opencode.model.transactions.SwapMetadata
import com.getcode.opencode.model.transactions.SwapState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

interface SwapRepository {
    suspend fun getSwap(
        swapId: SwapId,
        owner: KeyPair,
    ): Result<Swap>

    /** The pending swaps that can be decoded; an entry that can't be is left out. */
    suspend fun getPendingSwaps(owner: KeyPair): Result<List<Swap>>

    /**
     * Every pending swap, or a failure ([com.getcode.opencode.model.core.errors.GetPendingSwapsError.Undecodable])
     * when any entry can't be decoded. For a check that treats what the list lacks as not pending, such as the
     * block on a second withdrawal to the same owner, which has to fail closed.
     */
    suspend fun getEveryPendingSwap(owner: KeyPair): Result<List<Swap>>

    suspend fun pollForState(
        swapId: SwapId,
        owner: KeyPair,
        targetState: SwapState,
        maxAttempts: Int,
        interval: Duration,
    ): Result<SwapMetadata>
}