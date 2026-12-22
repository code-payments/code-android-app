package com.flipcash.shared.chat.ui.request

import com.getcode.util.format
import kotlin.time.Instant
internal actual fun paymentDate(instant: Instant): String = instant.format("MMM d")
