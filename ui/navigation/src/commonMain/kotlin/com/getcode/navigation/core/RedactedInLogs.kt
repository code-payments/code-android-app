package com.getcode.navigation.core

/**
 * A route or value whose `toString()` carries a secret (an account seed, for one) and so must not
 * be interpolated into a log line or breadcrumb.
 *
 * `toString()` itself stays as it is: a route's `toString()` is its navigation content key
 * ([com.getcode.navigation.contentKey]), so two routes that differ only in the secret must keep
 * different strings. Log sites print [logName] instead, through [forLog].
 */
interface RedactedInLogs {
    /** What a log line prints for this value. Must not contain the secret. */
    val logName: String
}

/** The text a log line may print for this value: [RedactedInLogs.logName] when it has one. */
fun Any?.forLog(): String = if (this is RedactedInLogs) logName else toString()

/**
 * The route name of a navigation content key, without its arguments. A content key is a route's
 * full `toString()`, so printing it whole prints every argument, secrets included.
 */
fun routeNameOf(contentKey: String): String = contentKey.substringBefore('(')
