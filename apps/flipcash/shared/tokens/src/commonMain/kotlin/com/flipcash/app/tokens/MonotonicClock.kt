package com.flipcash.app.tokens

/**
 * A clock that only moves forward, in milliseconds. Its zero is arbitrary, so compare two readings
 * from it and never read one as a date. The deposit wait and the sweep share it to order an arm
 * against the moment a sweep saw its USDC.
 */
internal fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L
