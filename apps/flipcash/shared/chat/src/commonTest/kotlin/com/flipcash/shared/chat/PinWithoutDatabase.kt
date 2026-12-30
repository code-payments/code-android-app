package com.flipcash.shared.chat

import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.delegates.RequestAccount
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk

/**
 * The request pin for a test with mocked data sources and no database: the store only goes to those
 * mocks, and a transaction runs its block. ChatAccountSwitchRoomTest tests the real pin on Room.
 */
internal val pinWithoutDatabase: (UserManager) -> RequestAccount? = {
    mockk {
        every { store } returns mockk()
        every { holds() } returns true
        coEvery { transaction(any()) } coAnswers { firstArg<suspend () -> Unit>()(); true }
    }
}
