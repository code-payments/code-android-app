package com.flipcash.app.lab.internal

import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.app.core.backup.AccessKeyBackupStore
import com.flipcash.app.core.toast.SystemToastController
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.userflags.UserFlagsCoordinator
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LabsScreenViewModelTest {

    private class MemoryStore(var stored: AccessKeyBackupRecord?) : AccessKeyBackupStore {
        override suspend fun read(owner: String) = stored
        override suspend fun write(owner: String, record: AccessKeyBackupRecord) {
            if (stored != AccessKeyBackupRecord.BackedUp) stored = record
        }
        override suspend fun overwrite(owner: String, record: AccessKeyBackupRecord) {
            stored = record
        }
    }

    private val main = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(main)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `Reset Access Key Backup puts a backed up account back to owing the backup`() = runTest(main) {
        val store = MemoryStore(AccessKeyBackupRecord.BackedUp)
        val coordinator = AccessKeyBackupCoordinator(store, backgroundScope)
        coordinator.open("owner")
        assertEquals(AccessKeyBackupRecord.BackedUp, coordinator.state.value.record)

        val toasts = mockk<SystemToastController>(relaxed = true)
        val viewModel = LabsScreenViewModel(
            userFlags = mockk<UserFlagsCoordinator>(relaxed = true),
            featureFlagController = mockk<FeatureFlagController>(relaxed = true),
            toastController = toasts,
            notificationsCard = mockk(relaxed = true),
            accessKeyBackup = coordinator,
        )

        viewModel.resetAccessKeyBackup()

        assertEquals(AccessKeyBackupRecord.Required, coordinator.state.value.record)
        assertTrue(coordinator.state.value.owesBackup)
        assertEquals(AccessKeyBackupRecord.Required, store.stored)
        verify { toasts.showToast(any<Int>()) }
    }
}
