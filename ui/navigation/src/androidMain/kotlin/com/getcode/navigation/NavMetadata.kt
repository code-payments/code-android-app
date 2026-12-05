package com.getcode.navigation

import com.getcode.libs.parcelable.Parcelable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.getcode.ui.core.drawnMarker
import com.getcode.navigation.results.NavResultKey
import com.getcode.navigation.results.NavigationRetVal
import java.lang.reflect.ParameterizedType
import kotlin.reflect.KClass

enum class NavMetadataKeys(val key: String, ) {
    IsNonDismissable("non_dismissable"),
    IsNonDraggable("non_draggable"),
    IsSheet("sheet"),
    IsWrapContentSheet("sheet_wrap_content"),
    IsHalfSheet("sheet_half"),
    IsFullscreenSheet("sheet_fullscreen"),
    IsTraySheet("sheet_tray"),
    IsSolitarySheet("sheet_solitary"),
    IsFullscreenOverlay("fullscreen_overlay"),
    NavResultKey("navresult_key"),
}

/**
 * DSL helper: registers an entry whose metadata is derived from [T]'s marker interfaces.
 *
 * Every destination is wrapped in a [Box] tagged with a stable screen-root id so the whole
 * screen is addressable as a single resource-id in UI tests (Maestro / UiAutomator, via
 * `testTagsAsResourceId`). The tag defaults to one derived from the route type name
 * ([screenRootTag], e.g. `AppRoute.Menu.Settings` → `settings_screen`); pass an explicit
 * [testTag] only when a route needs an id that differs from its type name.
 *
 * The same box writes a `Drawn:<tag>` trace section on its first frame ([drawnMarker]), which the
 * screen-open benchmarks time a route by.
 *
 * Keeping the tag here — at the one place every route is registered — means screen-root
 * test anchors live in a single file and can't drift out of sync with the screens.
 *
 * [metadata] replaces individual keys of the type-derived metadata for this registration only,
 * for a route whose presentation depends on something its type can't know (e.g. a
 * [WrapContentSheet] that one shell presents at full height).
 */
inline fun <reified T : NavKey> EntryProviderScope<NavKey>.annotatedEntry(
    testTag: String? = null,
    metadata: Map<String, Any> = emptyMap(),
    noinline content: @Composable (T) -> Unit
) {
    val resolvedTag = testTag ?: screenRootTag(T::class.simpleName)
    val tagged: @Composable (T) -> Unit = { key -> Box(Modifier.testTag(resolvedTag).drawnMarker(resolvedTag)) { content(key) } }
    entry(metadata = T::class.metadata() + metadata, content = tagged)
}

/**
 * Derives a screen-root test id from a route's simple type name: CamelCase becomes
 * snake_case with a `_screen` suffix (e.g. `UserProfile` → `user_profile_screen`,
 * `Scanner` → `scanner_screen`).
 */
fun screenRootTag(simpleName: String?): String {
    val base = (simpleName ?: "unknown")
        .replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
        .lowercase()
    return "${base}_screen"
}

/**
 * Compute metadata from a [KClass] by inspecting its marker interfaces.
 *
 * Uses Java reflection instead of Kotlin reflection (`allSupertypes`) to walk
 * the type hierarchy. Kotlin reflection requires `@Metadata` annotations on
 * every supertype in the chain; R8 strips those from library classes like
 * `NavKey`, causing [KotlinReflectionNotSupportedError] in release builds.
 */
fun KClass<*>.metadata(): Map<String, Any> {
    val resultClass = findNavigationRetValTypeArg(this.java)

    return mapOf(
        NavMetadataKeys.IsSheet.key to Sheet::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.IsWrapContentSheet.key to WrapContentSheet::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.IsHalfSheet.key to HalfSheet::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.IsFullscreenSheet.key to FullscreenSheet::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.IsTraySheet.key to TraySheet::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.IsSolitarySheet.key to SolitarySheet::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.IsFullscreenOverlay.key to FullscreenOverlay::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.IsNonDismissable.key to NonDismissableRoute::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.IsNonDraggable.key to NonDraggableRoute::class.java.isAssignableFrom(this.java),
        NavMetadataKeys.NavResultKey.key to (if (resultClass != null) {
            @Suppress("UNCHECKED_CAST")
            NavResultKey(
                this as KClass<NavigationRetVal<Parcelable>>,
                resultClass as KClass<Parcelable>
            )
        } else {
            ""
        })
    )
}

/**
 * Walk the generic interface/superclass hierarchy via Java reflection to find
 * `NavigationRetVal<T>` and return `T`'s [KClass], or null if not found.
 */
private fun findNavigationRetValTypeArg(cls: Class<*>): KClass<*>? {
    val targetName = NavigationRetVal::class.java.name
    val queue = ArrayDeque<java.lang.reflect.Type>()
    queue.addAll(cls.genericInterfaces)
    cls.genericSuperclass?.let { queue.add(it) }

    while (queue.isNotEmpty()) {
        val type = queue.removeFirst()
        if (type is ParameterizedType) {
            val rawType = type.rawType as? Class<*> ?: continue
            if (rawType.name == targetName) {
                return (type.actualTypeArguments.firstOrNull() as? Class<*>)?.kotlin
            }
            queue.addAll(rawType.genericInterfaces)
            rawType.genericSuperclass?.let { queue.add(it) }
        } else if (type is Class<*>) {
            queue.addAll(type.genericInterfaces)
            type.genericSuperclass?.let { queue.add(it) }
        }
    }
    return null
}

/**
 * Instance convenience: compute metadata from this object's runtime type.
 */
inline fun <reified T : Any> T.metadata(): Map<String, Any> = T::class.metadata()
