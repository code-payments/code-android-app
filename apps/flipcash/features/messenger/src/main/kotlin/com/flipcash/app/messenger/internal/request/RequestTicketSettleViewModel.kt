package com.flipcash.app.messenger.internal.request

import androidx.lifecycle.ViewModel
import com.flipcash.app.core.backup.MessageSendObserver
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * Hands the chat flow's send flight the observer to tell when a request's ticket has settled, so
 * the first-message push ask can wait for it. The flight is built in a composable, which Hilt does
 * not inject into.
 */
@HiltViewModel
internal class RequestTicketSettleViewModel @Inject constructor(
    val observer: MessageSendObserver,
) : ViewModel()
