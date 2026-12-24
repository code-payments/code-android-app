package com.flipcash.app.withdrawal.v2

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WithdrawAddressCarryOverTest {
    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `Change Amount keeps the address for the new amount`() {
        val viewModel = WithdrawAddressViewModel(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        viewModel.begin(mockk<WithdrawAmountResult>(relaxed = true))
        viewModel.textField.setTextAndPlaceCursorAtEnd(ADDRESS)
        viewModel.onTextChanged(ADDRESS)
        assertEquals(ADDRESS, viewModel.begin(mockk<WithdrawAmountResult>(relaxed = true)).value.text)
    }

    private companion object {
        const val ADDRESS = "11111111111111111111111111111111"
    }
}
