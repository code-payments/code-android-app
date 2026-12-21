package com.flipcash.app.auth.internal.accounts

import com.getcode.utils.encodeBase64
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Optional
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class AccountStoreOverrideTest {

    private class RecordingBytes : BlockStoreBytes {
        var stored: ByteArray? = null
        var writes = 0
        override suspend fun read(): ByteArray = stored ?: ByteArray(0)
        override suspend fun write(bytes: ByteArray): Boolean {
            writes++
            stored = bytes
            return true
        }
        override suspend fun delete() { stored = null }
    }

    private fun entropy(seed: Int): String = Random(seed).nextBytes(16).encodeBase64()

    private val untouchable: () -> Nothing = { error("an external store was reached") }

    @Test
    fun `an override's store is used without constructing either external store`() = runTest {
        val memory = processMemoryAccountStore()
        val store = buildAccountStore(
            override = Optional.of(AccountStoreOverride { memory }),
            blockStore = untouchable,
            systemAccountCopy = untouchable,
        )

        store.upsert(entropy(1))
        store.setDeleted(entropy(1), deleted = true)
        store.upsert(entropy(2))

        assertEquals(listOf(entropy(2)), store.all().map { it.entropy })
        assertEquals(2, store.allIncludingDeleted().size)
    }

    @Test
    fun `the process memory store reads empty and keeps what it was given`() = runTest {
        val store = processMemoryAccountStore()
        assertEquals(emptyList(), store.all())

        store.upsert(entropy(3))
        assertEquals(listOf(entropy(3)), store.all().map { it.entropy })

        store.clear()
        assertEquals(emptyList(), store.all())
    }

    @Test
    fun `no override builds the Block Store backed list`() = runTest {
        val blockStore = RecordingBytes()
        val store = buildAccountStore(Optional.empty(), { blockStore }, { null })

        store.upsert(entropy(4))

        assertEquals(1, blockStore.writes)
        assertNotNull(blockStore.stored)
        assertEquals(listOf(entropy(4)), store.all().map { it.entropy })
    }

    @Test
    fun `an override that answers null builds the Block Store backed list`() = runTest {
        val blockStore = RecordingBytes()
        val systemCopy = RecordingBytes()
        val store = buildAccountStore(
            override = Optional.of(AccountStoreOverride { null }),
            blockStore = { blockStore },
            systemAccountCopy = { systemCopy },
        )

        store.upsert(entropy(5))

        assertEquals(1, blockStore.writes)
        assertTrue(systemCopy.writes == 1)
    }
}
