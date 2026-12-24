package com.flipcash.services.internal.domain

import com.codeinc.flipcash.gen.activity.v1.Model
import com.codeinc.flipcash.gen.activity.v1.directlySentCryptoNotificationMetadata
import com.codeinc.flipcash.gen.activity.v1.notification
import com.codeinc.flipcash.gen.activity.v1.notificationId
import com.codeinc.flipcash.gen.activity.v1.receivedCryptoNotificationMetadata
import com.codeinc.flipcash.gen.activity.v1.indirectlySentCryptoNotificationMetadata
import com.codeinc.flipcash.gen.activity.v1.withdrewCryptoNotificationMetadata
import com.codeinc.flipcash.gen.activity.v1.depositedCryptoNotificationMetadata
import com.codeinc.flipcash.gen.activity.v1.boughtCryptoNotificationMetadata
import com.codeinc.flipcash.gen.activity.v1.soldCryptoNotificationMetadata
import com.codeinc.flipcash.gen.activity.v1.swappedCryptoNotificationMetadata
import com.codeinc.flipcash.gen.common.v1.cryptoPaymentAmount
import com.codeinc.flipcash.gen.common.v1.fiatPaymentAmount
import com.codeinc.flipcash.gen.common.v1.publicKey
import com.flipcash.services.models.NotificationMetadata
import com.flipcash.services.models.NotificationState
import com.flipcash.services.models.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActivityFeedMessageMapperTest {

    private val mapper = ActivityFeedMessageMapper()

    private val testIdBytes = ByteString.copyFrom(ByteArray(16) { it.toByte() })
    private val testTimestamp = Timestamp.newBuilder().setSeconds(1700000000).build()

    private fun baseNotification(
        block: com.codeinc.flipcash.gen.activity.v1.NotificationKt.Dsl.() -> Unit = {}
    ) = notification {
        id = notificationId { value = testIdBytes }
        localizedText = "Test notification"
        ts = testTimestamp
        state = Model.NotificationState.NOTIFICATION_STATE_COMPLETED
        block()
    }

    // --- Payment amount mapping ---

    @Test
    fun `no payment amount results in null amount`() {
        val proto = baseNotification()
        val result = mapper.map(proto)

        assertEquals("Test notification", result.text)
        assertNull(result.amount)
    }

    @Test
    fun `payment amount without mint produces LocalFiat via usdf path`() {
        val proto = baseNotification {
            paymentAmount = cryptoPaymentAmount {
                currency = "USD"
                nativeAmount = 5.0
                quarks = 5_000_000L
            }
        }

        val result = mapper.map(proto)
        val amount = result.amount

        assertNotNull(amount)
        assertEquals(5_000_000L, amount.underlyingTokenAmount.quarks)
        assertEquals(5.0, amount.nativeAmount.decimalValue, 0.01)
    }

    @Test
    fun `payment amount with mint produces LocalFiat with rate`() {
        val proto = baseNotification {
            paymentAmount = cryptoPaymentAmount {
                currency = "USD"
                nativeAmount = 10.0
                quarks = 100_000_000L
                mint = publicKey {
                    value = ByteString.copyFrom(ByteArray(32) { 1 })
                }
            }
        }

        val result = mapper.map(proto)
        val amount = result.amount

        assertNotNull(amount)
        assertEquals(100_000_000L, amount.underlyingTokenAmount.quarks)
        assertEquals(10.0, amount.nativeAmount.decimalValue, 0.01)
    }

    // --- Timestamp mapping ---

    @Test
    fun `timestamp is mapped from proto seconds`() {
        val proto = baseNotification()
        val result = mapper.map(proto)

        assertEquals(1700000000L, result.timestamp.epochSeconds)
    }

    // --- State mapping ---

    @Test
    fun `PENDING state mapped correctly`() {
        val proto = baseNotification {
            state = Model.NotificationState.NOTIFICATION_STATE_PENDING
        }
        assertEquals(NotificationState.PENDING, mapper.map(proto).state)
    }

    @Test
    fun `COMPLETED state mapped correctly`() {
        val proto = baseNotification {
            state = Model.NotificationState.NOTIFICATION_STATE_COMPLETED
        }
        assertEquals(NotificationState.COMPLETED, mapper.map(proto).state)
    }

    @Test
    fun `UNKNOWN state mapped correctly`() {
        val proto = baseNotification {
            state = Model.NotificationState.NOTIFICATION_STATE_UNKNOWN
        }
        assertEquals(NotificationState.UNKNOWN, mapper.map(proto).state)
    }

    // --- Metadata mapping ---

    @Test
    fun `directly sent crypto metadata`() {
        val proto = baseNotification {
            directlySentCrypto = directlySentCryptoNotificationMetadata {}
        }
        assertEquals(NotificationMetadata.DirectlySentCrypto(), mapper.map(proto).metadata)
    }

    @Test
    fun `received crypto metadata`() {
        val proto = baseNotification {
            receivedCrypto = receivedCryptoNotificationMetadata {}
        }
        assertEquals(NotificationMetadata.ReceivedCrypto(), mapper.map(proto).metadata)
    }

    @Test
    fun `withdrew crypto metadata`() {
        val proto = baseNotification {
            withdrewCrypto = withdrewCryptoNotificationMetadata {}
        }
        assertEquals(NotificationMetadata.WithdrewCrypto(), mapper.map(proto).metadata)
    }

    @Test
    fun `deposited crypto metadata`() {
        val proto = baseNotification {
            depositedCrypto = depositedCryptoNotificationMetadata {}
        }
        assertEquals(NotificationMetadata.DepositedCrypto, mapper.map(proto).metadata)
    }

    @Test
    fun `bought crypto metadata`() {
        val proto = baseNotification {
            boughtCrypto = boughtCryptoNotificationMetadata {}
        }
        assertEquals(NotificationMetadata.BoughtToken, mapper.map(proto).metadata)
    }

    @Test
    fun `sold crypto metadata`() {
        val proto = baseNotification {
            soldCrypto = soldCryptoNotificationMetadata {}
        }
        assertEquals(NotificationMetadata.SoldToken, mapper.map(proto).metadata)
    }

    @Test
    fun `swapped crypto executed carries the received amount`() {
        val proto = baseNotification {
            swappedCrypto = swappedCryptoNotificationMetadata {
                from = cryptoPaymentAmount {
                    currency = "USD"
                    nativeAmount = 5.0
                    quarks = 5_000_000L
                }
                toAmount = cryptoPaymentAmount {
                    currency = "USD"
                    nativeAmount = 4.9
                    quarks = 4_900_000L
                }
                fee = fiatPaymentAmount {
                    currency = "USD"
                    nativeAmount = 0.1
                }
                swapState = Model.SwapState.SWAP_STATE_SUCCEEDED
            }
        }

        val meta = mapper.map(proto).metadata
        assertIs<NotificationMetadata.SwappedCrypto>(meta)
        assertEquals(SwapState.SUCCEEDED, meta.swap.swapState)
        assertEquals(5_000_000L, meta.swap.from.underlyingTokenAmount.quarks)
        assertNotNull(meta.swap.toAmount)
        assertEquals(4_900_000L, meta.swap.toAmount.underlyingTokenAmount.quarks)
    }

    @Test
    fun `swapped crypto pending carries only the destination mint`() {
        val proto = baseNotification {
            swappedCrypto = swappedCryptoNotificationMetadata {
                from = cryptoPaymentAmount {
                    currency = "USD"
                    nativeAmount = 5.0
                    quarks = 5_000_000L
                }
                toMint = publicKey { value = ByteString.copyFrom(ByteArray(32) { it.toByte() }) }
                fee = fiatPaymentAmount {
                    currency = "USD"
                    nativeAmount = 0.1
                }
                swapState = Model.SwapState.SWAP_STATE_PENDING
            }
        }

        val meta = mapper.map(proto).metadata
        assertIs<NotificationMetadata.SwappedCrypto>(meta)
        assertEquals(SwapState.PENDING, meta.swap.swapState)
        assertNull(meta.swap.toAmount)
    }

    @Test
    fun `withdrew crypto carries swap metadata when present`() {
        val proto = baseNotification {
            withdrewCrypto = withdrewCryptoNotificationMetadata {
                swapMetadata = swappedCryptoNotificationMetadata {
                    from = cryptoPaymentAmount {
                        currency = "USD"
                        nativeAmount = 5.0
                        quarks = 5_000_000L
                    }
                    toAmount = cryptoPaymentAmount {
                        currency = "USD"
                        nativeAmount = 4.9
                        quarks = 4_900_000L
                    }
                    fee = fiatPaymentAmount {
                        currency = "USD"
                        nativeAmount = 0.1
                    }
                    swapState = Model.SwapState.SWAP_STATE_SUCCEEDED
                }
            }
        }

        val meta = mapper.map(proto).metadata
        assertIs<NotificationMetadata.WithdrewCrypto>(meta)
        assertNotNull(meta.swapMetadata)
        assertEquals(SwapState.SUCCEEDED, meta.swapMetadata.swapState)
    }

    @Test
    fun `indirectly sent crypto metadata has creator and canCancel`() {
        val vaultBytes = ByteArray(32) { 42 }
        val proto = baseNotification {
            indirectlySentCrypto = indirectlySentCryptoNotificationMetadata {
                vault = publicKey { value = ByteString.copyFrom(vaultBytes) }
                canInitiateCancelAction = true
            }
        }

        val metadata = mapper.map(proto).metadata
        assertIs<NotificationMetadata.IndirectlySentCrypto>(metadata)
        assertTrue(metadata.canCancel)
        assertEquals(vaultBytes.toList(), metadata.creator.bytes)
    }

    @Test
    fun `no metadata set maps to Unknown`() {
        val proto = baseNotification()
        assertEquals(NotificationMetadata.Unknown, mapper.map(proto).metadata)
    }

    // --- Currency code mapping ---

    @Test
    fun `invalid currency code falls back to USD`() {
        val proto = baseNotification {
            paymentAmount = cryptoPaymentAmount {
                currency = "INVALID"
                nativeAmount = 1.0
                quarks = 1_000_000L
            }
        }

        val result = mapper.map(proto)
        assertNotNull(result.amount)
    }

    // --- Swap amounts (see model.proto: multi-mint operations carry amounts in additional_metadata) ---

    @Test
    fun `an executed swap reports the source side as its amount`() {
        val sourceMintBytes = ByteArray(32) { 7 }
        val proto = baseNotification {
            swappedCrypto = swappedCryptoNotificationMetadata {
                from = cryptoPaymentAmount {
                    currency = "USD"
                    nativeAmount = 5.0
                    quarks = 5_000_000L
                    mint = publicKey { value = ByteString.copyFrom(sourceMintBytes) }
                }
                toAmount = cryptoPaymentAmount {
                    currency = "USD"
                    nativeAmount = 4.9
                    quarks = 4_900_000L
                    mint = publicKey { value = ByteString.copyFrom(ByteArray(32) { 9 }) }
                }
                fee = fiatPaymentAmount {
                    currency = "USD"
                    nativeAmount = 0.1
                }
                swapState = Model.SwapState.SWAP_STATE_SUCCEEDED
            }
        }

        val amount = mapper.map(proto).amount

        assertNotNull(amount)
        assertEquals(5_000_000L, amount.underlyingTokenAmount.quarks)
        assertEquals(5.0, amount.nativeAmount.decimalValue, 0.01)
        assertEquals(Mint(sourceMintBytes.toList()).base58(), amount.mint.base58())
    }

    @Test
    fun `a pending swap reports the source side as its amount`() {
        val sourceMintBytes = ByteArray(32) { 7 }
        val proto = baseNotification {
            swappedCrypto = swappedCryptoNotificationMetadata {
                from = cryptoPaymentAmount {
                    currency = "USD"
                    nativeAmount = 5.0
                    quarks = 5_000_000L
                    mint = publicKey { value = ByteString.copyFrom(sourceMintBytes) }
                }
                toMint = publicKey { value = ByteString.copyFrom(ByteArray(32) { 9 }) }
                fee = fiatPaymentAmount {
                    currency = "USD"
                    nativeAmount = 0.1
                }
                swapState = Model.SwapState.SWAP_STATE_PENDING
            }
        }

        val amount = mapper.map(proto).amount

        assertNotNull(amount)
        assertEquals(5_000_000L, amount.underlyingTokenAmount.quarks)
        assertEquals(Mint(sourceMintBytes.toList()).base58(), amount.mint.base58())
    }

    @Test
    fun `an explicit payment amount still wins over the swap metadata`() {
        val proto = baseNotification {
            paymentAmount = cryptoPaymentAmount {
                currency = "USD"
                nativeAmount = 12.0
                quarks = 12_000_000L
            }
            swappedCrypto = swappedCryptoNotificationMetadata {
                from = cryptoPaymentAmount {
                    currency = "USD"
                    nativeAmount = 5.0
                    quarks = 5_000_000L
                }
                toMint = publicKey { value = ByteString.copyFrom(ByteArray(32) { 9 }) }
                fee = fiatPaymentAmount {
                    currency = "USD"
                    nativeAmount = 0.1
                }
                swapState = Model.SwapState.SWAP_STATE_PENDING
            }
        }

        val amount = mapper.map(proto).amount

        assertNotNull(amount)
        assertEquals(12_000_000L, amount.underlyingTokenAmount.quarks)
    }

    // --- Returned payment ---

    private fun returnedPayment() = Model.ReturnedPayment.newBuilder()
        .setChatId(com.codeinc.flipcash.gen.common.v1.Common.ChatId.newBuilder().setValue(ByteString.copyFrom(ByteArray(32) { 7 })))
        .setMessageId(com.codeinc.flipcash.gen.messaging.v1.Model.MessageId.newBuilder().setValue(99L))
        .build()

    @Test
    fun `returned payment on a sent notification is mapped`() {
        val proto = baseNotification {
            directlySentCrypto = Model.DirectlySentCryptoNotificationMetadata.newBuilder()
                .setReturnedPayment(returnedPayment())
                .build()
        }

        val meta = assertIs<NotificationMetadata.DirectlySentCrypto>(mapper.map(proto).metadata)

        assertEquals(99L, meta.returnedPayment?.messageId)
        assertNull(meta.boostedReaction)
        assertNull(meta.requestedPayment)
    }

    @Test
    fun `returned payment on a received notification is mapped`() {
        val proto = baseNotification {
            receivedCrypto = Model.ReceivedCryptoNotificationMetadata.newBuilder()
                .setReturnedPayment(returnedPayment())
                .build()
        }

        val meta = assertIs<NotificationMetadata.ReceivedCrypto>(mapper.map(proto).metadata)

        assertEquals(99L, meta.returnedPayment?.messageId)
    }

    // --- Withdrawal swap evidence: the deprecated per-withdrawal `swap_state` as a fallback. ---

    private fun withdrewMeta(
        deprecatedValue: Int? = null,
        swapValue: Int? = null,
    ): NotificationMetadata.WithdrewCrypto {
        val proto = baseNotification {
            withdrewCrypto = withdrewCryptoNotificationMetadata {
                deprecatedValue?.let { swapStateValue = it }
                swapValue?.let { v ->
                    swapMetadata = swappedCryptoNotificationMetadata {
                        from = cryptoPaymentAmount {
                            currency = "USD"
                            nativeAmount = 5.0
                            quarks = 5_000_000L
                        }
                        fee = fiatPaymentAmount {
                            currency = "USD"
                            nativeAmount = 0.1
                        }
                        swapStateValue = v
                    }
                }
            }
        }
        return mapper.map(proto).metadata as NotificationMetadata.WithdrewCrypto
    }

    @Test
    fun `withdrawal with neither swap field is legacy`() {
        val meta = withdrewMeta()
        assertNull(meta.swapMetadata)
        assertNull(meta.swapState)
    }

    @Test
    fun `deprecated swap state of zero is no evidence`() {
        assertNull(withdrewMeta(deprecatedValue = 0).swapState)
    }

    @Test
    fun `deprecated swap state alone is carried`() {
        val pending = withdrewMeta(deprecatedValue = Model.SwapState.SWAP_STATE_PENDING_VALUE)
        val failed = withdrewMeta(deprecatedValue = Model.SwapState.SWAP_STATE_FAILED_VALUE)

        assertNull(pending.swapMetadata)
        assertEquals(SwapState.PENDING, pending.swapState)
        assertEquals(SwapState.FAILED, failed.swapState)
    }

    @Test
    fun `an unrecognized non-zero deprecated state is evidence of an unknown state`() {
        assertEquals(SwapState.UNKNOWN, withdrewMeta(deprecatedValue = 99).swapState)
    }

    @Test
    fun `an unrecognized swap metadata state reads unknown, not absent`() {
        val meta = withdrewMeta(swapValue = 99)

        assertEquals(SwapState.UNKNOWN, meta.swapMetadata?.swapState)
        assertNull(meta.swapState)
    }

    @Test
    fun `swap metadata with no destination still yields its state`() {
        // No `to` is set on the swap: the entry must survive with the swap's own state.
        val meta = withdrewMeta(swapValue = Model.SwapState.SWAP_STATE_PENDING_VALUE)

        assertEquals(SwapState.PENDING, meta.swapMetadata?.swapState)
    }

    // --- Withdrawal source fallback: no `payment_amount`, so the swap's source side is the amount. ---

    private val withdrawalSourceMint = ByteArray(32) { 5 }

    private fun withdrawalWithSource(
        explicitPayment: Boolean = false,
        feeNative: Double = 0.1,
        feeSet: Boolean = true,
        state: Model.SwapState = Model.SwapState.SWAP_STATE_PENDING,
        executedTo: (com.codeinc.flipcash.gen.common.v1.CryptoPaymentAmountKt.Dsl.() -> Unit)? = null,
        source: (com.codeinc.flipcash.gen.common.v1.CryptoPaymentAmountKt.Dsl.() -> Unit)? = {
            currency = "EUR"
            nativeAmount = 4.6
            quarks = 5_000_000L
            mint = publicKey { value = ByteString.copyFrom(withdrawalSourceMint) }
        },
    // Through the wire, so what the mapper sees is what a server sends: a field never set is absent,
    // not a default that happens to read as zero.
    ) = mapper.map(Model.Notification.parseFrom(
        baseNotification {
            if (explicitPayment) {
                paymentAmount = cryptoPaymentAmount {
                    currency = "USD"
                    nativeAmount = 12.0
                    quarks = 12_000_000L
                }
            }
            withdrewCrypto = withdrewCryptoNotificationMetadata {
                swapMetadata = swappedCryptoNotificationMetadata {
                    if (source != null) from = cryptoPaymentAmount { source() }
                    if (executedTo != null) {
                        toAmount = cryptoPaymentAmount {
                            mint = publicKey { value = ByteString.copyFrom(ByteArray(32) { 9 }) }
                            executedTo()
                        }
                    } else {
                        toMint = publicKey { value = ByteString.copyFrom(ByteArray(32) { 9 }) }
                    }
                    if (feeSet) {
                        fee = fiatPaymentAmount {
                            currency = "USD"
                            nativeAmount = feeNative
                        }
                    }
                    swapState = state
                }
            }
        }.toByteArray(),
    ))

    @Test
    fun `a withdrawal with no payment amount reports its swap source as the amount`() {
        val amount = withdrawalWithSource().amount

        assertNotNull(amount)
        assertEquals(5_000_000L, amount.underlyingTokenAmount.quarks)
        assertEquals(4.6, amount.nativeAmount.decimalValue, 0.01)
        assertEquals(com.getcode.opencode.model.financial.CurrencyCode.EUR, amount.nativeAmount.currencyCode)
        assertEquals(Mint(withdrawalSourceMint.toList()).base58(), amount.mint.base58())
    }

    @Test
    fun `a usdf withdrawal source with no mint reads as plain fiat`() {
        val amount = withdrawalWithSource(source = {
            currency = "USD"
            nativeAmount = 5.0
            quarks = 5_000_000L
        }).amount

        assertNotNull(amount)
        assertEquals(5_000_000L, amount.underlyingTokenAmount.quarks)
        assertEquals(Mint.usdf.base58(), amount.mint.base58())
    }

    @Test
    fun `an explicit payment amount wins over a withdrawal swap source`() {
        val amount = withdrawalWithSource(explicitPayment = true).amount

        assertNotNull(amount)
        assertEquals(12_000_000L, amount.underlyingTokenAmount.quarks)
    }

    @Test
    fun `an absent withdrawal source gives no amount`() {
        assertNull(withdrawalWithSource(source = null).amount)
    }

    @Test
    fun `a zero-quark withdrawal source gives no amount, even on another mint`() {
        val onOtherMint = withdrawalWithSource(source = {
            currency = "USD"
            nativeAmount = 0.0
            quarks = 0L
            mint = publicKey { value = ByteString.copyFrom(withdrawalSourceMint) }
        })
        val onUsdf = withdrawalWithSource(source = {
            currency = "USD"
            nativeAmount = 0.0
            quarks = 0L
        })

        assertNull(onOtherMint.amount)
        assertNull(onUsdf.amount)
    }

    @Test
    fun `a withdrawal source with a malformed mint gives no amount and does not throw`() {
        val result = withdrawalWithSource(source = {
            currency = "USD"
            nativeAmount = 5.0
            quarks = 5_000_000L
            mint = publicKey { value = ByteString.copyFrom(ByteArray(7) { 1 }) }
        })

        assertNull(result.amount)
        assertIs<NotificationMetadata.WithdrewCrypto>(result.metadata)
    }

    @Test
    fun `an unusable withdrawal source never carries a non-finite rate into the swap metadata`() {
        val zeroOnOtherMint = withdrawalWithSource(source = {
            currency = "USD"
            nativeAmount = 0.0
            quarks = 0L
            mint = publicKey { value = ByteString.copyFrom(withdrawalSourceMint) }
        })
        val malformed = withdrawalWithSource(source = {
            currency = "USD"
            nativeAmount = 5.0
            quarks = 5_000_000L
            mint = publicKey { value = ByteString.copyFrom(ByteArray(7) { 1 }) }
        })

        for (result in listOf(zeroOnOtherMint, malformed)) {
            val swap = assertIs<NotificationMetadata.WithdrewCrypto>(result.metadata).swapMetadata
            assertNotNull(swap)
            assertTrue(swap.from.rate.fx.isFinite(), "rate ${swap.from.rate.fx} must be finite")
        }
    }

    private val unreadableNativeAmounts = listOf(
        "NaN" to Double.NaN,
        "+Inf" to Double.POSITIVE_INFINITY,
        "-Inf" to Double.NEGATIVE_INFINITY,
        "negative" to -4.6,
    )

    @Test
    fun `a withdrawal source with an unreadable native amount gives no amount and a refused nested source`() {
        for ((name, native) in unreadableNativeAmounts) {
            val result = withdrawalWithSource(source = {
                currency = "EUR"
                nativeAmount = native
                quarks = 5_000_000L
                mint = publicKey { value = ByteString.copyFrom(withdrawalSourceMint) }
            })

            assertNull(result.amount, "$name: top-level amount")
            val swap = assertIs<NotificationMetadata.WithdrewCrypto>(result.metadata).swapMetadata
            assertNotNull(swap, "$name: swap metadata stays")
            assertEquals(0L, swap.from.underlyingTokenAmount.quarks, "$name: nested source is not fabricated")
            assertEquals(0L, swap.from.nativeAmount.quarks, "$name: nested native amount")
            assertTrue(swap.from.rate.fx.isFinite(), "$name: rate ${swap.from.rate.fx} must be finite")
            assertEquals(SwapState.PENDING, swap.swapState, "$name: state still read")
        }
    }

    @Test
    fun `an unreadable usdf withdrawal source is refused the same way`() {
        for ((name, native) in unreadableNativeAmounts) {
            val result = withdrawalWithSource(source = {
                currency = "USD"
                nativeAmount = native
                quarks = 5_000_000L
            })

            assertNull(result.amount, "$name: top-level amount")
            val swap = assertIs<NotificationMetadata.WithdrewCrypto>(result.metadata).swapMetadata
            assertNotNull(swap)
            assertEquals(0L, swap.from.underlyingTokenAmount.quarks, "$name: nested source")
        }
    }

    @Test
    fun `an explicit payment amount survives an unreadable swap source`() {
        for ((name, native) in unreadableNativeAmounts) {
            val result = withdrawalWithSource(explicitPayment = true, source = {
                currency = "EUR"
                nativeAmount = native
                quarks = 5_000_000L
                mint = publicKey { value = ByteString.copyFrom(withdrawalSourceMint) }
            })

            val amount = assertNotNull(result.amount, "$name: explicit amount kept")
            assertEquals(12_000_000L, amount.underlyingTokenAmount.quarks, "$name")
            val swap = assertIs<NotificationMetadata.WithdrewCrypto>(result.metadata).swapMetadata
            assertNotNull(swap)
            assertEquals(0L, swap.from.underlyingTokenAmount.quarks, "$name: nested source")
        }
    }

    // --- Q49: Fee and Amount sent are carried only when the feed entry carries the value. ---

    private val executedMint = PublicKey(List<Byte>(32) { 9 })

    private fun readableExecuted(): com.codeinc.flipcash.gen.common.v1.CryptoPaymentAmountKt.Dsl.() -> Unit = {
        currency = "USD"
        nativeAmount = 4.9
        quarks = 4_900_000L
    }

    private fun unreadableExecuted(native: Double): com.codeinc.flipcash.gen.common.v1.CryptoPaymentAmountKt.Dsl.() -> Unit = {
        currency = "USD"
        nativeAmount = native
        quarks = 4_900_000L
    }

    private fun NotificationMetadata.withdrawal() = assertIs<NotificationMetadata.WithdrewCrypto>(this)

    @Test
    fun `an unset fee is not carried, and the rest of the swap still reads`() {
        val result = withdrawalWithSource(feeSet = false, state = Model.SwapState.SWAP_STATE_SUCCEEDED, executedTo = readableExecuted())

        val meta = result.metadata!!.withdrawal()
        val swap = assertNotNull(meta.swapMetadata)
        assertEquals(false, meta.feeCarried)
        assertEquals(SwapState.SUCCEEDED, swap.swapState)
        assertEquals(4_900_000L, assertNotNull(swap.toAmount).underlyingTokenAmount.quarks)
        assertEquals(executedMint.base58(), swap.toMint.base58())
        assertEquals(5_000_000L, swap.from.underlyingTokenAmount.quarks)
    }

    @Test
    fun `an explicit zero fee is carried as a zero fee`() {
        val result = withdrawalWithSource(feeNative = 0.0, state = Model.SwapState.SWAP_STATE_SUCCEEDED, executedTo = readableExecuted())

        val meta = result.metadata!!.withdrawal()
        assertEquals(true, meta.feeCarried)
        assertEquals(0L, assertNotNull(meta.swapMetadata).fee.quarks)
    }

    @Test
    fun `a readable fee is carried with its amount`() {
        val meta = withdrawalWithSource(feeNative = 0.25).metadata!!.withdrawal()

        assertEquals(true, meta.feeCarried)
        assertEquals(0.25, assertNotNull(meta.swapMetadata).fee.decimalValue, 0.001)
    }

    @Test
    fun `an unreadable fee is not carried and never becomes a huge number, beside a readable executed amount`() {
        for ((name, native) in unreadableNativeAmounts) {
            val result = withdrawalWithSource(
                feeNative = native,
                state = Model.SwapState.SWAP_STATE_SUCCEEDED,
                executedTo = readableExecuted(),
            )

            val meta = result.metadata!!.withdrawal()
            val swap = assertNotNull(meta.swapMetadata, "$name: swap metadata stays")
            assertEquals(false, meta.feeCarried, "$name: fee carried")
            assertEquals(0L, swap.fee.quarks, "$name: placeholder fee")
            assertEquals(4_900_000L, assertNotNull(swap.toAmount, "$name: valid executed amount survives").underlyingTokenAmount.quarks)
            assertEquals(5_000_000L, swap.from.underlyingTokenAmount.quarks, "$name: source survives")
            assertEquals(SwapState.SUCCEEDED, swap.swapState, "$name: state")
        }
    }

    @Test
    fun `an unreadable executed amount is no executed amount, and keeps the destination mint and state`() {
        for ((name, native) in unreadableNativeAmounts) {
            val result = withdrawalWithSource(
                feeNative = 0.1,
                state = Model.SwapState.SWAP_STATE_SUCCEEDED,
                executedTo = unreadableExecuted(native),
            )

            val meta = result.metadata!!.withdrawal()
            val swap = assertNotNull(meta.swapMetadata, "$name: swap metadata stays")
            assertNull(swap.toAmount, "$name: no fabricated zero payout")
            assertEquals(executedMint.base58(), swap.toMint.base58(), "$name: destination mint")
            assertEquals(SwapState.SUCCEEDED, swap.swapState, "$name: state")
            assertEquals(true, meta.feeCarried, "$name: valid fee survives")
            assertEquals(0.1, swap.fee.decimalValue, 0.001, "$name: valid fee amount")
            assertEquals(5_000_000L, swap.from.underlyingTokenAmount.quarks, "$name: source survives")
        }
    }

    @Test
    fun `an unreadable fee and an unreadable executed amount are each refused on their own`() {
        for ((name, native) in unreadableNativeAmounts) {
            val result = withdrawalWithSource(
                feeNative = native,
                state = Model.SwapState.SWAP_STATE_SUCCEEDED,
                executedTo = unreadableExecuted(native),
            )

            val meta = result.metadata!!.withdrawal()
            val swap = assertNotNull(meta.swapMetadata, "$name: swap metadata stays")
            assertEquals(false, meta.feeCarried, "$name: fee carried")
            assertNull(swap.toAmount, "$name: executed amount")
            assertEquals(executedMint.base58(), swap.toMint.base58(), "$name: destination mint")
            assertEquals(SwapState.SUCCEEDED, swap.swapState, "$name: state")
        }
    }

    @Test
    fun `a readable executed amount is carried, including an explicit zero`() {
        val readable = withdrawalWithSource(state = Model.SwapState.SWAP_STATE_SUCCEEDED, executedTo = readableExecuted())
        val zero = withdrawalWithSource(
            state = Model.SwapState.SWAP_STATE_SUCCEEDED,
            executedTo = { currency = "USD"; nativeAmount = 0.0; quarks = 0L },
        )

        assertEquals(4_900_000L, assertNotNull(readable.metadata!!.withdrawal().swapMetadata?.toAmount).underlyingTokenAmount.quarks)
        assertEquals(0L, assertNotNull(zero.metadata!!.withdrawal().swapMetadata?.toAmount).underlyingTokenAmount.quarks)
    }

    @Test
    fun `an ordinary swap keeps converting an unreadable native amount as it did`() {
        // Only the withdrawal path refuses these: a plain SWAPPED_CRYPTO is not touched.
        val result = mapper.map(
            baseNotification {
                swappedCrypto = swappedCryptoNotificationMetadata {
                    from = cryptoPaymentAmount {
                        currency = "USD"
                        nativeAmount = Double.NaN
                        quarks = 5_000_000L
                    }
                    toMint = publicKey { value = ByteString.copyFrom(ByteArray(32) { 9 }) }
                    fee = fiatPaymentAmount {
                        currency = "USD"
                        nativeAmount = 0.1
                    }
                    swapState = Model.SwapState.SWAP_STATE_PENDING
                }
            },
        )

        val meta = assertIs<NotificationMetadata.SwappedCrypto>(result.metadata)
        assertEquals(5_000_000L, meta.swap.from.underlyingTokenAmount.quarks)
        assertEquals(5_000_000L, assertNotNull(result.amount).underlyingTokenAmount.quarks)
    }

    @Test
    fun `an ordinary executed swap keeps its executed amount, as it did`() {
        val result = mapper.map(
            baseNotification {
                swappedCrypto = swappedCryptoNotificationMetadata {
                    from = cryptoPaymentAmount {
                        currency = "USD"
                        nativeAmount = 5.0
                        quarks = 5_000_000L
                    }
                    toAmount = cryptoPaymentAmount {
                        mint = publicKey { value = ByteString.copyFrom(ByteArray(32) { 9 }) }
                        currency = "USD"
                        nativeAmount = Double.NaN
                        quarks = 4_900_000L
                    }
                    swapState = Model.SwapState.SWAP_STATE_SUCCEEDED
                }
            },
        )

        val swap = assertIs<NotificationMetadata.SwappedCrypto>(result.metadata).swap
        assertNotNull(swap.toAmount)
        assertEquals(0L, swap.fee.quarks)
    }

    @Test
    fun `a withdrawal with no swap metadata still has no amount`() {
        val result = mapper.map(
            baseNotification { withdrewCrypto = withdrewCryptoNotificationMetadata { } },
        )

        assertNull(result.amount)
    }
}
