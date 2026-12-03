package com.getcode.ui.core

import android.os.Trace

internal actual fun traceDrawn(name: String) {
    if (!Trace.isEnabled()) return
    Trace.beginSection("Drawn:$name")
    Trace.endSection()
}
