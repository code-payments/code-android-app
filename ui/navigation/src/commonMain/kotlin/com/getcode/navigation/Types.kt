package com.getcode.navigation

import androidx.navigation3.runtime.NavKey

interface Sheet: NavKey
interface WrapContentSheet: NavKey

/**
 * Rests at half the screen height, so the top of the screen underneath stays visible.
 *
 * The sheet fills that height whatever the content's own height is, so content should size itself
 * to what it is given rather than restating the fraction. It is draggable further up only while the
 * content reports it has something below the fold — see
 * [com.getcode.ui.utils.AllowSheetExpansionWhenScrollable].
 */
interface HalfSheet: NavKey
/**
 * Rests at the full height of the screen, status bar included.
 *
 * Every other sheet stops at 92.5%, which leaves the screen behind it visible as a reminder that
 * the sheet is a layer over something. A route that is a screen in its own right — one someone
 * works through rather than glances at — has nothing to gain from that sliver and loses the room
 * it costs. [com.getcode.navigation.scenes.ModalBottomSheetSceneStrategy] squares off the top
 * corners and insets the content past the status bar for these, so the result reads as a screen
 * that arrived from the bottom rather than a card wedged against the top of the display.
 *
 * Declare it alongside [Sheet]; on its own it does nothing, exactly as [HalfSheet] does not.
 */
interface FullscreenSheet: NavKey
/**
 * Draws the route as a tray: the route's content is a card (`ui/components`'s `Tray` or `TrayStack`)
 * on the screen's bottom edge, edge to edge, with its contents above the navigation bar and
 * keyboard, on a sheet with no surface of its own.
 * The sheet hugs the card's height, as a [WrapContentSheet] does, and keeps the in-window seam, so
 * dialogs, the tab bar and sheet stacking layer over and under it as they do for any sheet.
 *
 * Declare it alongside [Sheet]; on its own it does nothing. It wins over [HalfSheet] and
 * [FullscreenSheet].
 */
interface TraySheet: NavKey
interface NonDismissableRoute: NavKey
interface NonDraggableRoute: NavKey
interface SolitarySheet: NavKey

/**
 * A full-screen route drawn over whatever is beneath it, sheets included, rather than in place of
 * it: [com.getcode.navigation.scenes.FullscreenOverlaySceneStrategy] keeps the entries below
 * composed, so a sheet stays open, scroll position and all, while this is up and is still there
 * when it pops. The route draws its own backdrop and animates its own entry and exit.
 */
interface FullscreenOverlay: NavKey
