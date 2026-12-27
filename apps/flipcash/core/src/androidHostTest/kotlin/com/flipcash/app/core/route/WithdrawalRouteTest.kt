package com.flipcash.app.core.route

import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.core.withdrawal.WithdrawalStep
import com.getcode.navigation.flow.migrateRestoredStack
import com.getcode.solana.keys.Mint
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class WithdrawalRouteTest {
    private val serializer = AppRoute.Transfers.Withdrawal.serializer()

    @Test
    fun `Money and restored reserve routes enter Withdraw v2`() {
        for (mint in listOf(null, Mint.usdf, Mint.usdc)) {
            val route = AppRoute.Transfers.Withdrawal(mint)
            val saved = Json.encodeToString(serializer, route)
            val restored = Json.decodeFromString(serializer, saved)
            assertEquals(route, restored)
            assertEquals(listOf(WithdrawalStep.Dollars), restored.initialStack)
        }
    }

    @Test
    fun `an old route with the default mint enters Withdraw v2`() {
        assertEquals(listOf(WithdrawalStep.Dollars), Json.decodeFromString(serializer, "{}").initialStack)
    }

    @Test
    fun `an old withdrawal selection sheet can still be decoded for dismissal`() {
        val restored = Json.decodeFromString(
            AppRoute.Sheets.TokenSelection.serializer(),
            """{"purpose":{"type":"com.flipcash.app.core.tokens.TokenPurpose.Withdraw"}}""",
        )
        assertEquals(TokenPurpose.Withdraw, restored.purpose)
    }

    @Test
    fun `old picker and intro steps decode and drop out of the nested stack`() {
        val old = listOf(WithdrawalStep.SelectToken, WithdrawalStep.UsdcInformational)
        assertEquals(emptyList(), migrateRestoredStack(old))
    }

    @Test
    fun `another currency starts at its own amount`() {
        val mint = Mint(List(32) { 9 })
        assertEquals(listOf(WithdrawalStep.Amount(mint)), AppRoute.Transfers.Withdrawal(mint).initialStack)
    }
}
