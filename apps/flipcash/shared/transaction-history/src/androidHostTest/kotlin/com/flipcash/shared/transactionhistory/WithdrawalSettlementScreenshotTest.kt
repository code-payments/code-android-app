package com.flipcash.shared.transactionhistory

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageState
import com.flipcash.app.core.feed.SwapState
import com.flipcash.app.core.feed.SwappedCryptoMetadata
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.models.UserProfile
import com.flipcash.shared.transactionhistory.internal.TransactionDetailsMapper
import com.flipcash.shared.transactionhistory.internal.TransactionItemMapper
import com.getcode.opencode.compose.ExchangeStub
import com.getcode.opencode.compose.LocalExchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.FakeResourceHelper
import kotlinx.datetime.TimeZone
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Renders each withdrawal settlement, fed as a *completed* outer notification through the real
 * mappers, as the Money Recent Activity row and as the Details screen it opens, in the dark theme.
 * Writes PNGs to `build/screenshots/`. Fixtures, not an assertion test: the assertions live in
 * [WithdrawalSettlementTest] and [MoneyWithdrawalRowTest].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class WithdrawalSettlementScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val resources = FakeResourceHelper()
    private val detailsMapper = TransactionDetailsMapper(resources)
    private val itemMapper = TransactionItemMapper(resources)
    private val destination = Mint.usdc
    private val at = Instant.fromEpochSeconds(1_700_000_000L)

    private fun fiat(v: Double) =
        LocalFiat(usdf = Fiat(v, CurrencyCode.USD), nativeAmount = Fiat(v, CurrencyCode.USD))

    private fun swap(state: SwapState, to: LocalFiat? = null) = SwappedCryptoMetadata(
        from = fiat(20.0),
        toMint = destination,
        toAmount = to,
        fee = Fiat(0.5, CurrencyCode.USD),
        swapState = state,
    )

    private fun feed(metadata: MessageMetadata.WithdrewCrypto) = ActivityFeedMessageWithToken(
        ActivityFeedMessage(
            id = listOf<Byte>(1, 2, 3),
            text = "Withdrew",
            amount = fiat(20.0),
            timestamp = at,
            state = MessageState.COMPLETED,
            metadata = metadata,
        ),
        token = null,
    ) to emptyMap<String, UserProfile>()

    @Before
    fun stubImageLoader() {
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .components {
                    add(
                        Interceptor { chain ->
                            SuccessResult(
                                image = ColorImage(color = 0x00000000),
                                request = chain.request,
                                dataSource = DataSource.MEMORY,
                            ) as ImageResult
                        },
                    )
                }
                .build()
        }
    }

    private val cases = mapOf(
        "pending" to MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING)),
        "failed" to MessageMetadata.WithdrewCrypto(swap(SwapState.FAILED)),
        "unknown" to MessageMetadata.WithdrewCrypto(swap(SwapState.UNKNOWN)),
        "confirmed" to MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, to = fiat(19.5))),
        "legacy" to MessageMetadata.WithdrewCrypto(),
    )

    /** [age] is how long ago the entry landed; an hour keeps the row clear of its "Just now" minute. */
    private fun money(name: String, age: Duration = 1.hours, file: String = "money_$name.png") {
        val item = itemMapper.map(feed(cases.getValue(name)))
        shoot(file) { MoneyActivityRow(item, now = at + age, timeZone = TimeZone.UTC) }
    }

    private fun details(name: String) {
        val details = detailsMapper.map(feed(cases.getValue(name)))
        shoot("details_$name.png") { TransactionDetailsContent(details = details) }
    }

    @Test fun moneyPending() = money("pending")
    @Test fun moneyFailed() = money("failed")
    @Test fun moneyUnknown() = money("unknown")
    @Test fun moneyConfirmed() = money("confirmed")
    @Test fun moneyConfirmedJustNow() = money("confirmed", age = 0.seconds, file = "money_confirmed_justnow.png")
    @Test fun moneyLegacy() = money("legacy")
    @Test fun moneyUnreadableLocalRecord() = shoot("money_unreadable_local.png") {
        MoneyActivitySection(
            transactions = emptyList(),
            showEmpty = true,
            processing = ProcessingWithdrawal(amount = null, startedAt = null),
        )
    }

    /** No shared id links the two, so both show (see MoneyWithdrawalRowTest). */
    @Test fun moneyLocalRecordAndPendingFeedEntry() = shoot("money_local_and_feed_pending.png") {
        MoneyActivitySection(
            transactions = listOf(itemMapper.map(feed(cases.getValue("pending")))),
            showEmpty = true,
            processing = ProcessingWithdrawal(amount = null, startedAt = null),
        )
    }

    @Test fun detailsPending() = details("pending")
    @Test fun detailsFailed() = details("failed")
    @Test fun detailsUnknown() = details("unknown")
    @Test fun detailsConfirmed() = details("confirmed")
    @Test fun detailsLegacy() = details("legacy")

    private fun shoot(file: String, content: @Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashPreview(showBackground = true) {
                CompositionLocalProvider(LocalExchange provides ExchangeStub(context = LocalContext.current)) {
                    content()
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }

        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(
            root.width.takeIf { it > 0 } ?: 800,
            root.height.takeIf { it > 0 } ?: 1720,
            Bitmap.Config.ARGB_8888,
        )
        root.draw(Canvas(bitmap))
        val out = File("build/screenshots/withdrawal-settlement").apply { mkdirs() }
        File(out, file).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${File(out, file).absolutePath}")
    }
}
