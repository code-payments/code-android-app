package com.getcode.ui.components.bars

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.getcode.manager.BottomBarManager
import com.getcode.manager.TopBarManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch


@Composable
fun rememberBarManager(
    coroutineScope: CoroutineScope = rememberCoroutineScope()
) =
    remember(coroutineScope) {
        BarManager(coroutineScope)
    }

class BarManager(
    private val coroutineScope: CoroutineScope
) {
    /** What the ordinary hosts (every screen and sheet) show: messages with no owner. */
    val barMessages = BarMessages()

    private val heldBy = MutableStateFlow<String?>(null)
    private val scopes = mutableMapOf<String, BarMessages>()

    init {
        coroutineScope.launch {
            TopBarManager.messages.collect { currentMessages ->
                barMessages.topBar.value = currentMessages.firstOrNull()
            }
        }
        coroutineScope.launch {
            combine(BottomBarManager.messages, heldBy) { messages, holder ->
                nextBottomBar(messages, host = null, holder = holder)
            }.collect { barMessages.bottomBar.value = it }
        }
    }

    /**
     * The messages for the overlay [owner], which hosts its own bars. Other messages are not shown
     * there, so the overlay answers only what it raised.
     */
    fun scoped(owner: String): BarMessages = scopes.getOrPut(owner) {
        BarMessages().also { target ->
            coroutineScope.launch {
                BottomBarManager.messages.collect { messages ->
                    target.bottomBar.value = nextBottomBar(messages, host = owner, holder = null)
                }
            }
        }
    }

    /**
     * While an overlay [owner] is up the ordinary hosts show nothing, whatever the queue holds:
     * their messages wait and show once it is released with null.
     */
    fun hold(owner: String?) {
        heldBy.value = owner
    }
}

/**
 * The message a host shows: the first one raised for it. The ordinary host is [host] null, and it
 * shows nothing while an overlay holds the bars.
 */
internal fun nextBottomBar(
    messages: List<BottomBarManager.BottomBarMessage>,
    host: String?,
    holder: String?,
): BottomBarManager.BottomBarMessage? {
    if (host == null && holder != null) return null
    return messages.firstOrNull { it.owner == host }
}
