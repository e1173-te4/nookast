// Raise vulnerable transitive build libraries to their fixed versions; the list lives in
// gradle/dependency-floors.txt. This block covers the build classpath (AGP and its
// dependencies); the allprojects block below covers lint, KSP and the project configurations.
buildscript {
    val floors = file("gradle/dependency-floors.txt").readLines().map { it.trim() }
        .filter { it.isNotBlank() && !it.startsWith("#") }
    dependencies {
        constraints {
            // Guava needs a flavour suffix; the build classpath is JVM-only.
            floors.forEach { floor ->
                add("classpath", if (floor.contains(":guava:")) "$floor-jre" else floor) { because("security advisory floor") }
            }
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baselineprofile) apply false
    alias(libs.plugins.spotless)
}

// Formatting (plan 8.5): ktlint with the rules of .editorconfig; CI runs spotlessCheck.
spotless {
    kotlin {
        target("app/src/**/*.kt", "baselineprofile/src/**/*.kt")
        ktlint(libs.versions.ktlint.get())
    }
    kotlinGradle {
        target("*.gradle.kts", "app/*.gradle.kts", "baselineprofile/*.gradle.kts")
        ktlint(libs.versions.ktlint.get())
    }
}

// "group:artifact" to the lowest allowed version.
val dependencyFloors = file("gradle/dependency-floors.txt").readLines().map { it.trim() }
    .filter { it.isNotBlank() && !it.startsWith("#") }
    .associate { it.substringBeforeLast(':') to it.substringAfterLast(':') }

fun versionParts(version: String): List<Int> =
    version.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }

fun isBelow(version: String, floor: String): Boolean {
    val a = versionParts(version)
    val b = versionParts(floor)
    for (i in 0 until maxOf(a.size, b.size)) {
        val diff = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (diff != 0) return diff < 0
    }
    return false
}

allprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            val floor = dependencyFloors["${requested.group}:${requested.name}"] ?: return@eachDependency
            val version = requested.version?.takeIf { it.matches(Regex("""\d+(\.\d+)*(-.+)?""")) } ?: return@eachDependency
            if (version.isNotEmpty() && isBelow(version, floor)) {
                // Guava publishes -jre and -android flavours of the same version.
                val flavour = if (requested.name == "guava") "-" + version.substringAfter('-', "jre") else ""
                useVersion(floor + flavour)
                because("security advisory floor")
            }
        }
    }
}
