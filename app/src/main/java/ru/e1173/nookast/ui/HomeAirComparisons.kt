package ru.e1173.nookast.ui

import androidx.annotation.PluralsRes
import kotlin.math.floor
import ru.e1173.nookast.R

/**
 * What all that listening is as long as (BL-119). Every figure has its source in
 * `design/explorations/dashboard-stats-2026-12/SPEC.md`, «Сравнения»: a new one goes there first.
 */
internal enum class AirComparison(
    /** How many of its units an hour of listening holds. */
    private val perHour: Double,
    /** From how many hours it is worth telling. */
    private val fromHours: Int,
    @param:PluralsRes val phrase: Int,
    /** A round figure reads better than a false precision. */
    private val roundTo: Long = 1,
) {
    MOON(1 / 75.83, 152, R.plurals.air_moon),
    ISS(60 / 90.0, 3, R.plurals.air_iss),
    GAGARIN(60 / 108.0, 4, R.plurals.air_gagarin),
    VOYAGER(1 / 48.0, 96, R.plurals.air_voyager),
    LORD_OF_THE_RINGS(60 / 682.0, 23, R.plurals.air_rings),
    NIBELUNG(1 / 15.0, 30, R.plurals.air_nibelung),
    WAR_AND_PEACE(1 / 70.4, 141, R.plurals.air_war_and_peace),
    TENNIS(60 / 665.0, 23, R.plurals.air_tennis),
    SINGAPORE(60 / 1120.0, 38, R.plurals.air_singapore),
    SUNLIGHT(3600 / 500.0, 1, R.plurals.air_sunlight),
    ORBIT(0.107, 19, R.plurals.air_orbit),
    BAMBOO(0.91 / 24, 53, R.plurals.air_bamboo),
    ESPRESSO(3600 / 25.0, 1, R.plurals.air_espresso, roundTo = 10),
    SNAIL(1.0, 5, R.plurals.air_snail),
    SLOTH(1.2, 5, R.plurals.air_sloth),
    TORTOISE(0.26, 12, R.plurals.air_tortoise),
    FOOTBALL(60 / 90.0, 3, R.plurals.air_football),
    TRAIN(1 / 153.0, 306, R.plurals.air_train),
    HEART(3600.0, 1, R.plurals.air_heart, roundTo = 1_000),
    NAILS(3.47 / 730.5, 422, R.plurals.air_nails),
    CAGE(3600 / 273.0, 1, R.plurals.air_cage),
    TITANIC(60 / 194.0, 7, R.plurals.air_titanic),
    ;

    fun count(hours: Long): Long = floor(hours * perHour + 1e-9).toLong() / roundTo * roundTo

    fun fits(hours: Long): Boolean = hours >= fromHours
}

/**
 * One comparison for this visit. It hangs on [seed] and on the listening being long enough: another
 * hour of listening does not swap the joke while Home is open.
 */
internal fun airComparison(hours: Long, seed: Int): AirComparison? =
    AirComparison.entries.filter { it.fits(hours) }.minByOrNull { ((it.ordinal + 1L) * 2_654_435_761L xor seed.toLong()) * 0x5851F42D4C957F2DL }
