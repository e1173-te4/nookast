package ru.e1173.nookast.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until

const val PACKAGE = "ru.e1173.nookast"
private const val WAIT_MS = 5_000L

/**
 * What a listener does most (plan 5.6), driven through the accessibility tree so it works in either
 * language: the Dashboard, the podcast list, a podcast page and Now Playing. The device must be
 * signed in once by hand; without a session only the sign-in screen is measured.
 */
fun MacrobenchmarkScope.signedIn(): Boolean =
    device.wait(Until.hasObject(By.scrollable(true)), WAIT_MS) &&
        device.findObject(By.descContains("Settings")) != null ||
        device.findObject(By.descContains("Настройки")) != null

fun MacrobenchmarkScope.scrollCurrentList() {
    // Compose replaces nodes as it scrolls: each fling finds the list again and a stale one is skipped.
    for (direction in listOf(Direction.DOWN, Direction.UP)) {
        runCatching {
            val list = device.findObject(By.scrollable(true)) ?: return
            list.setGestureMargin(device.displayWidth / 8)
            list.fling(direction)
        }
        device.waitForIdle()
    }
}

fun MacrobenchmarkScope.openTab(vararg names: String): Boolean {
    val tab = names.firstNotNullOfOrNull { device.findObject(By.text(it)) } ?: return false
    tab.click()
    device.waitForIdle()
    return true
}

fun MacrobenchmarkScope.openFirstPodcast() {
    if (!openTab("Podcasts", "Подкасты")) return
    device.wait(Until.hasObject(By.scrollable(true)), WAIT_MS)
    scrollBothPodcastViews()
    runCatching { device.findObject(By.scrollable(true))?.children?.firstOrNull { it.isClickable }?.click() }
    device.waitForIdle()
    scrollCurrentList()
    openEpisodeCard()
    device.pressBack()
    device.waitForIdle()
}

/** The library as large covers and as a list: both are long lists with rows of their own (BL-102). */
fun MacrobenchmarkScope.scrollBothPodcastViews() {
    for (names in listOf(arrayOf("Large covers", "Крупные обложки"), arrayOf("List", "Список"))) {
        names.firstNotNullOfOrNull { device.findObject(By.desc(it)) }?.click()
        device.waitForIdle()
        scrollCurrentList()
    }
}

/** The connection card of Now Playing: opened from its pill and closed (BL-115). */
fun MacrobenchmarkScope.openConnectionCard() {
    val pill = device.findObject(By.descContains("Tap to open")) ?: device.findObject(By.descContains("чтобы открыть"))
        ?: return
    pill.click()
    device.waitForIdle()
    device.pressBack()
    device.waitForIdle()
}

/** An episode row of the podcast page opens its card (APK-3.19); the card is scrolled and closed. */
fun MacrobenchmarkScope.openEpisodeCard() {
    val opened = runCatching {
        device.findObject(By.scrollable(true))?.children?.lastOrNull { it.isClickable }?.click()
    }.isSuccess
    if (!opened) return
    device.waitForIdle()
    scrollCurrentList()
    device.pressBack()
    device.waitForIdle()
}

/** The two long lists whose rows the profile must know: the Feed and Up next. */
fun MacrobenchmarkScope.scrollEpisodeLists() {
    for (names in listOf(arrayOf("Feed", "Лента"), arrayOf("Up next", "Очередь"), arrayOf("Home", "Главная"))) {
        if (!openTab(*names)) continue
        device.wait(Until.hasObject(By.scrollable(true)), WAIT_MS)
        repeat(2) { scrollCurrentList() }
    }
}

/** The mini player opens Now Playing when something has been played on the device before. */
fun MacrobenchmarkScope.openNowPlaying(): Boolean {
    val mini = device.findObject(By.descContains("Open player")) ?: device.findObject(By.descContains("Открыть плеер"))
        ?: return false
    mini.click()
    device.wait(Until.hasObject(By.text("About").pkg(PACKAGE)), WAIT_MS)
    openConnectionCard()
    device.pressBack()
    device.waitForIdle()
    return true
}
