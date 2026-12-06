package com.getcode.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [SystemBarIcons] requests and how [SystemBarIconsState] resolves them: the newest request naming a
 * bar wins, a bar nobody names follows the app's appearance, and a request leaves with its screen.
 */
class SystemBarIconsTest {

    @Test
    fun `with no request each bar follows the app's appearance`() {
        val state = SystemBarIconsState(appIsDark = false)
        assertFalse(state.lightStatusBarIcons)
        assertFalse(state.lightNavigationBarIcons)

        state.appIsDark = true
        assertTrue(state.lightStatusBarIcons)
        assertTrue(state.lightNavigationBarIcons)
    }

    @Test
    fun `a stay-dark surface asks for light icons on both bars in the light appearance`() {
        val state = SystemBarIconsState(appIsDark = false)
        scene(state) { StayDarkSystemBars() }.using { scene ->
            scene.render(0)
            assertTrue(state.lightStatusBarIcons)
            assertTrue(state.lightNavigationBarIcons)
        }
        assertFalse(state.lightStatusBarIcons, "the request stayed after its surface left")
    }

    @Test
    fun `the newest request wins, and leaving gives the bars back to what is beneath`() {
        val state = SystemBarIconsState(appIsDark = false)
        var top by mutableStateOf(true)
        scene(state) {
            StayDarkSystemBars()
            if (top) SystemBarIcons(lightStatusBarIcons = false)
        }.using { scene ->
            scene.render(0)
            assertFalse(state.lightStatusBarIcons, "the newer request for dark icons lost")

            top = false
            scene.render(16 * MS)
            assertTrue(state.lightStatusBarIcons, "the stay-dark surface's request did not take back over")
        }
    }

    @Test
    fun `a null bar is left to the request beneath it`() {
        val state = SystemBarIconsState(appIsDark = false)
        scene(state) {
            StayDarkSystemBars()
            // A sheet over the scrim: its navigation bar is its own surface, its status bar is not.
            SystemBarIcons(lightStatusBarIcons = null, lightNavigationBarIcons = false)
        }.using { scene ->
            scene.render(0)
            assertTrue(state.lightStatusBarIcons, "the status bar did not fall through to the surface beneath")
            assertFalse(state.lightNavigationBarIcons, "the sheet's navigation bar did not take its own appearance")
        }
    }

    @Test
    fun `a request that changes its value keeps its place`() {
        val state = SystemBarIconsState(appIsDark = true)
        var overCover by mutableStateOf(true)
        var sheetUp by mutableStateOf(false)
        scene(state) {
            SystemBarIcons(lightStatusBarIcons = overCover)
            if (sheetUp) SystemBarIcons(lightStatusBarIcons = false)
        }.using { scene ->
            scene.render(0)
            sheetUp = true
            scene.render(16 * MS)
            overCover = false
            scene.render(32 * MS)
            overCover = true
            scene.render(48 * MS)
            assertFalse(state.lightStatusBarIcons, "a changed value jumped over the newer request")
        }
    }

    private fun scene(state: SystemBarIconsState, content: @Composable () -> Unit) =
        ImageComposeScene(width = 10, height = 10, density = Density(1f), coroutineContext = Dispatchers.Unconfined) {
            CompositionLocalProvider(LocalSystemBarIcons provides state, content = content)
        }

    private inline fun <T> ImageComposeScene.using(block: (ImageComposeScene) -> T): T =
        try { block(this) } finally { close() }

    private companion object {
        const val MS = 1_000_000L
    }
}
