package ru.e1173.nookast.designsystem

/**
 * Debug builds only: which glass to draw, from the launch extra `nookast.glass`, so one install
 * can measure the glasses against each other (section 2 of the 1.2.8 plan). `legacy` draws
 * [legacyGlass] on Android 12 and newer too, `veil` draws a plain veil, anything else the default.
 */
internal object GlassDebug {
    // The debug build is not debuggable (app/build.gradle.kts), so BuildConfig.DEBUG is false there.
    val enabled = ru.e1173.nookast.BuildConfig.BUILD_TYPE == "debug"

    @Volatile
    var mode: String? = null
}
