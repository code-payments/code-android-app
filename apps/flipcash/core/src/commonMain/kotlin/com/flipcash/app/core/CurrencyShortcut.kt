package com.flipcash.app.core

import com.flipcash.core.resources.Res
import com.flipcash.core.resources.action_createYourOwnCurrency
import com.flipcash.core.resources.action_currencyLeaderboard
import com.flipcash.core.resources.ic_coins_add
import com.flipcash.core.resources.ic_globe
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource

/**
 * A screen the Currencies screen opens from a tile, and Settings from a row while the
 * Currencies in Settings flag is on, in the order both list them.
 */
enum class CurrencyShortcut(
    /** The tile's and the row's label. */
    val title: StringResource,
    /** The tile's and the row's glyph. */
    val icon: DrawableResource,
    /** The screen the tile or the row opens. */
    val route: AppRoute,
    /** The test tag the Currencies screen's tile carries. */
    val tileTag: String,
) {
    CreateCurrency(
        title = Res.string.action_createYourOwnCurrency,
        icon = Res.drawable.ic_coins_add,
        route = AppRoute.Token.CurrencyCreator,
        tileTag = "wallet_tile_create_currency",
    ),
    Leaderboard(
        title = Res.string.action_currencyLeaderboard,
        icon = Res.drawable.ic_globe,
        route = AppRoute.Token.Discovery,
        tileTag = "wallet_tile_discover_currencies",
    ),
}
