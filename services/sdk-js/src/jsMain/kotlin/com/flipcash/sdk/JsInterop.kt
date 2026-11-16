package com.flipcash.sdk

/** JS `WeakSet`: identity membership, so a look-alike object is never a member. */
internal external class WeakSet<T : Any> {
    fun add(value: T): WeakSet<T>
    fun has(value: Any?): Boolean
}

/** JS `WeakMap`: keeps state off the exported objects, so `util.inspect` can't reach it. */
internal external class WeakMap<K : Any, V : Any> {
    fun get(key: K): V?
    fun set(key: K, value: V): WeakMap<K, V>
}
