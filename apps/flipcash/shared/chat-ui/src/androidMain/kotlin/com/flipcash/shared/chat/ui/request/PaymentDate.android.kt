package com.flipcash.shared.chat.ui.request

import com.getcode.util.format
import kotlin.time.Instant
import android.text.format.DateFormat
import java.util.Locale

internal actual fun paymentDate(instant: Instant): String {
    val locale = Locale.getDefault()
    return instant.format(DateFormat.getBestDateTimePattern(locale, "MMMd"), locale)
}
