package com.flipcash.app.core.navigation

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute

/**
 * The tab set the bar draws: Groups, which is today's Chats tab, and Money, which is today's Wallet
 * tab (frames node 13729:413 and node 13729:744). The Scanner and You routes still resolve; they
 * just have no tab.
 */
enum class NavBarShell(val tabs: List<NavBarButton>) {
    GroupMoney(listOf(NavBarButton.Chats, NavBarButton.Wallet)),
}

/**
 * The tab the bar highlights for [backStack]: the first route from the base that is one of this
 * shell's tab homes, or null when none is (the caller picks the fallback).
 */
fun NavBarShell.selectedTab(backStack: List<NavKey>): NavBarButton? =
    backStack.firstNotNullOfOrNull { route -> (route as? AppRoute)?.asNavBarTab()?.takeIf { it in tabs } }

/**
 * Whether [route] is one of this shell's tab homes, which the bar is drawn over. Scanner and You are not, so they are
 * drawn without the bar.
 */
fun NavBarShell.isTabHome(route: NavKey?): Boolean =
    (route as? AppRoute)?.asNavBarTab()?.let { it in tabs } == true

/** The shell the app is drawing, for screens that lay out around the Group Money bar. */
val LocalNavBarShell = staticCompositionLocalOf { NavBarShell.GroupMoney }
