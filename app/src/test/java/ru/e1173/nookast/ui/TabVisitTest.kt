package ru.e1173.nookast.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.ui.theme.NookastTheme

/** How long Home keeps its comparison (BL-119). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class TabVisitTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `another tab is another visit, a turned screen is not`() {
        val tab = mutableStateOf("HOME")
        var visit = 0
        val restoration = StateRestorationTester(compose)
        restoration.setContent { visit = rememberTabVisit(tab.value) }
        compose.waitForIdle()
        val first = visit
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(first, visit)

        tab.value = "QUEUE"
        compose.waitForIdle()
        tab.value = "HOME"
        compose.waitForIdle()
        assertNotEquals(first, visit)
    }

    @Test
    fun `Home sees a new visit when the app comes back, not when a page is closed`() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        val navigator = AppNavigator(AppDestination.HOME, emptyMap())
        var home = 0
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                NookastTheme {
                    AppNavHost(navigator, remember { HazeState() }, { RouteFrame(lazy = true, 0.dp, 0.dp, 0.dp, ownTopBar = false) }) { route ->
                        if (route == Route.Home) home = LocalTabVisit.current
                    }
                }
            }
        }
        compose.waitForIdle()
        val first = home
        fun page() {
            compose.runOnUiThread { navigator.push(Route.Episode(1)) }
            compose.waitForIdle()
            compose.runOnUiThread { navigator.pop() }
            compose.waitForIdle()
        }
        page()
        assertEquals(first, home)

        compose.runOnUiThread {
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.waitForIdle()
        val second = home
        assertNotEquals(first, second)
        page()
        assertEquals(second, home)
    }
}
