package com.flipcash.app.notifications

import kotlin.time.Instant

/**
 * The time a pushed message's line shows in its notification: when the message was sent, not when
 * the notification posted. FCM can hold a push in Doze, and posting waits for sign-in, so the two
 * can be minutes apart.
 *
 * @param messageTimestamp the pushed message's own timestamp, null when the push carries only its id
 * @param pushSentTimeMillis `RemoteMessage.sentTime`, 0 when FCM did not set it
 */
fun planMessageLineTime(messageTimestamp: Instant?, pushSentTimeMillis: Long, nowMillis: Long): Long =
    messageTimestamp?.toEpochMilliseconds()
        ?: pushSentTimeMillis.takeIf { it > 0 }
        ?: nowMillis
