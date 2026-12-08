package com.flipcash.app.tipping.internal.search

/** A search model for a test that doesn't search: reading from it fails the test. */
internal fun unusedSearchModel() = GroupListSearchModel(source = { error("search is not under test") })
