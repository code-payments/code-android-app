package com.flipcash.app.tipping.internal

import com.flipcash.app.tipping.internal.search.SearchResults

/**
 * The Groups list's inline search as the screen draws it. Opaque outside the module: the screen
 * hands it from the view model to [com.flipcash.app.tipping.ChatsScreenContent].
 */
class ChatSearch internal constructor(
    internal val isSearching: Boolean,
    /** Null until something other than whitespace is typed: the list shows as it was. */
    internal val results: SearchResults?,
) {
    companion object {
        val Off = ChatSearch(isSearching = false, results = null)
    }
}
