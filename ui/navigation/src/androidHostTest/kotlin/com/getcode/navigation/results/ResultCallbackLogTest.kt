package com.getcode.navigation.results

import android.os.Parcel
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation3.runtime.NavKey
import com.getcode.libs.parcelable.Parcelable
import com.getcode.navigation.contentKey
import com.getcode.navigation.core.RedactedInLogs
import com.getcode.utils.TraceManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber
import kotlin.test.assertTrue

private const val SECRET = "fake-seed-for-tests"

/** The route that asked for the result. Its `toString()`, and so its content key, holds the secret. */
private data class SecretCaller(val secret: String) : NavKey, RedactedInLogs {
    override val logName: String get() = "SecretCaller(secret=<redacted>)"
}

private data class SecretResultRoute(val secret: String) : NavigationRetVal<Payload>

private object Payload : Parcelable {
    override fun describeContents(): Int = 0
    override fun writeToParcel(dest: Parcel, flags: Int) = Unit
}

/** Only reached when no callback is registered, which these tests never do. */
private object UnusedController : NavResultController {
    override fun <K : NavigationRetVal<T>, T : Parcelable> put(
        callerEntryId: NavKey,
        key: NavResultKey<K, T>,
        value: NavResultOrCanceled<T>,
    ) = error("unused")

    override fun <K : NavigationRetVal<T>, T : Parcelable> take(
        callerEntryId: NavKey,
        key: NavResultKey<K, T>,
    ): NavResultOrCanceled<T>? = error("unused")

    override fun <K : NavigationRetVal<T>, T : Parcelable> clear(
        callerEntryId: NavKey,
        key: NavResultKey<K, T>,
    ) = error("unused")

    override fun <K : NavigationRetVal<T>, T : Parcelable> observeChanges(
        callerEntryId: NavKey,
        key: NavResultKey<K, T>,
    ): Flow<NavResultOrCanceled<T>?> = emptyFlow()
}

/**
 * The dispatcher's log lines name the caller by its route name. Its content key is the route's
 * `toString()`, so logging it whole would put the route's secret in the log.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp")
class ResultCallbackLogTest {

    @get:Rule
    val compose = createComposeRule()

    private val lines = mutableListOf<String>()
    private val tree = object : Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            synchronized(lines) { lines += message }
        }
    }

    @Before
    fun setUp() {
        TraceManager.initialize()
        Timber.plant(tree)
    }

    @After
    fun tearDown() {
        Timber.uproot(tree)
    }

    private fun dispatch(callback: () -> Unit) {
        val store = NavResultStoreImpl(UnusedController)
        val caller = SecretCaller(SECRET)
        val key = key<SecretResultRoute, Payload>()
        var done = false
        store.registerCallback(caller, key) {
            try {
                callback()
            } finally {
                done = true
            }
        }
        store.deliverOrPersist(caller, key, NavResultOrCanceled.ReturnValue(Payload))
        compose.setContent { store.ResultCallbackDispatcherEffect(caller.contentKey()) }
        compose.waitUntil(timeoutMillis = 10_000) { done }
    }

    private fun snapshot(): List<String> = synchronized(lines) { lines.toList() }

    @Test
    fun `invoking a queued callback logs the caller's route name`() {
        dispatch { }

        val all = snapshot()
        assertTrue(
            all.any { "ResultCallbackDispatcherEffect: callerEntryId=SecretCaller, invoking" in it },
            all.toString(),
        )
        assertTrue(all.none { SECRET in it }, all.filter { SECRET in it }.toString())
    }

    @Test
    fun `a throwing callback logs the caller's route name`() {
        dispatch { error("callback failed") }

        val all = snapshot()
        assertTrue(
            all.any { "Error invoking nav result callback for SecretCaller" in it },
            all.toString(),
        )
        assertTrue(all.none { SECRET in it }, all.filter { SECRET in it }.toString())
    }
}
