package com.flipcash.app.internal.ui

import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.getcode.navigation.FullscreenOverlay
import com.getcode.navigation.Sheet
import com.getcode.navigation.SolitarySheet
import com.getcode.navigation.WrapContentSheet

/**
 * What the shell tells the backup prompt about the screen (spec A2, A3). The route and the modal
 * state are separate: the foreground arm presents over any restored route, including an open chat,
 * and only waits for a modal to close, while an in-use prompt also needs the Groups tab root.
 */
internal data class AccessKeyBackupSurface(
    /** The Groups tab root is the top route. */
    val isGroupsRootIdle: Boolean,
    /** A sheet, the bill or a bottom-bar prompt covers the screen. */
    val hasOpenPresentation: Boolean,
)

/**
 * Whether [key] is drawn over the screen beneath it rather than in place of it. An ordinary push is
 * not: a chat or a token screen covers nothing the prompt would sit under.
 */
internal fun isPresentedOverScreen(key: NavKey): Boolean =
    key is Sheet || key is WrapContentSheet || key is SolitarySheet || key is FullscreenOverlay

/**
 * @param isOverlayUp The bill or a [com.getcode.manager.BottomBarManager] message is showing. The
 * bill is drawn on the base entry and the bars at the root, so neither is a route.
 */
internal fun accessKeyBackupSurface(
    backStack: List<NavKey>,
    isOverlayUp: Boolean,
): AccessKeyBackupSurface = AccessKeyBackupSurface(
    isGroupsRootIdle = backStack.lastOrNull() == AppRoute.Tabs.Chats,
    hasOpenPresentation = isOverlayUp || backStack.any(::isPresentedOverScreen),
)
