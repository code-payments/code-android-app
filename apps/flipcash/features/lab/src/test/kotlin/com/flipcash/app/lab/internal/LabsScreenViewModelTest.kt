package com.flipcash.app.lab.internal

import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.app.core.backup.AccessKeyBackupStore
import com.flipcash.app.core.toast.SystemToastController
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.userflags.Field
import com.flipcash.app.userflags.UserFlagsCoordinator
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
            userFlags = userFlags(),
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

    /** A relaxed coordinator whose resolved flags carry [coinbase] as the effective Enable Coinbase value. */
    private fun userFlags(coinbase: Boolean = false) = mockk<UserFlagsCoordinator>(relaxed = true) {
        every { resolvedFlags } returns MutableStateFlow(
            mockk(relaxed = true) { every { coinbaseOnRamp.effectiveValue } returns coinbase },
        )
    }

    private fun viewModel(
        userFlags: UserFlagsCoordinator,
        betaOverride: Boolean = true,
    ) = LabsScreenViewModel(
        userFlags = userFlags,
        featureFlagController = mockk<FeatureFlagController>(relaxed = true) {
            every { observeOverride() } returns MutableStateFlow(betaOverride)
        },
        toastController = mockk<SystemToastController>(relaxed = true),
        notificationsCard = mockk(relaxed = true),
        accessKeyBackup = mockk(relaxed = true),
    )

    @Test
    fun `flipping Enable Coinbase off or on writes an explicit override`() {
        val userFlags = userFlags()
        val viewModel = viewModel(userFlags)

        viewModel.setCoinbaseEnabled(false)
        viewModel.setCoinbaseEnabled(true)

        verify(exactly = 1) { userFlags.set(Field.CoinbaseOnRamp, false) }
        verify(exactly = 1) { userFlags.set(Field.CoinbaseOnRamp, true) }
    }

    @Test
    fun `turning the beta override off clears the Coinbase override`() {
        val userFlags = userFlags()

        viewModel(userFlags).disableBetaFeatures()

        verify(exactly = 1) { userFlags.clear(Field.CoinbaseOnRamp) }
    }

    @Test
    fun `flipping Enable Coinbase after Beta Overrides is off writes nothing`() {
        val userFlags = userFlags()
        val viewModel = viewModel(userFlags, betaOverride = false)

        viewModel.setCoinbaseEnabled(false)
        viewModel.setCoinbaseEnabled(true)

        verify(exactly = 0) { userFlags.set(any<Field<Any, Any>>(), any()) }
    }

    @Test
    fun `Enable Coinbase opens on the resolved value before the first emission`() {
        assertTrue(viewModel(userFlags(coinbase = true)).coinbaseEnabled.value)
    }
}
