package com.flipcash.app.tokens

import javax.inject.Qualifier

/**
 * The [kotlinx.coroutines.CoroutineScope] that lives as long as the process, for singletons that
 * observe a flow for the whole session. Tests pass their own scope in its place.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
