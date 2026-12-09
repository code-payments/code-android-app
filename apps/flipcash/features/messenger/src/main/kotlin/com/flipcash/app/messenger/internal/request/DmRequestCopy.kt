package com.flipcash.app.messenger.internal.request

/**
 * The counterpart's first name for the DM Request/Send copy: the first word of their display name,
 * or of [fallbackName] (the "unnamed user" name) when theirs is empty.
 */
internal fun counterpartFirstName(name: String?, fallbackName: String): String =
    name?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
        ?: fallbackName.trim().substringBefore(' ')
