package com.flipcash.app.myaccount.internal.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals

class BlockedPeopleCountTest {

    @Test
    fun `restart blanks the row, then shows the total`() = runTest {
        val seen = mutableListOf<Int?>()
        val count = BlockedPeopleCount(backgroundScope, { flowOf(null, 3) }) { seen += it }
        count.restart()
        runCurrent()
        assertEquals(listOf(null, null, 3), seen)
    }

    @Test
    fun `a verified empty list shows zero and a failure stays blank`() = runTest {
        val seen = mutableListOf<Int?>()
        var source: Flow<Int?> = flowOf(null, 0)
        val count = BlockedPeopleCount(backgroundScope, { source }) { seen += it }
        count.restart()
        runCurrent()
        assertEquals(0, seen.last())
        source = flowOf(null, null)
        count.restart()
        runCurrent()
        assertEquals(null, seen.last())
    }

    @Test
    fun `restart drops the earlier count`() = runTest {
        val seen = mutableListOf<Int?>()
        val first = MutableSharedFlow<Int?>()
        var source: Flow<Int?> = first
        val count = BlockedPeopleCount(backgroundScope, { source }) { seen += it }
        count.restart()
        runCurrent()
        source = emptyFlow()
        count.restart()
        runCurrent()
        assertEquals(0, first.subscriptionCount.value)
        first.emit(9)
        runCurrent()
        assertEquals(listOf<Int?>(null, null), seen)
    }
}
