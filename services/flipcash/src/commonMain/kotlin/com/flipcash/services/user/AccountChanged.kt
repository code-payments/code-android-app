package com.flipcash.services.user

/**
 * A request refused because the account it was started for is no longer the one signed in. Nothing
 * was sent: the request would have been signed by, or written to the store of, another account.
 */
class AccountChanged : IllegalStateException("The account changed")
