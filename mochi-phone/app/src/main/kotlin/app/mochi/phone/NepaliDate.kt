package app.mochi.phone

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Today in Bikram Sambat, in Nepali ("आइतबार, २० मंसिर २०८३"), for the other home's date line (2026-12-06). No library and
 * no network: the month lengths below were generated with the nepali-datetime package (1 Baisakh 2080 = 14 April 2023)
 * and cover BS 2080-2095 (to April 2039); outside that the line is simply left out.
 */
internal object NepaliDate {
    private val START: LocalDate = LocalDate.of(2023, 4, 14)
    private const val FIRST_YEAR = 2080
    private val MONTHS = arrayOf(
        intArrayOf(31, 32, 31, 32, 31, 30, 30, 30, 29, 29, 30, 30), // 2080
        intArrayOf(31, 32, 31, 32, 31, 30, 30, 30, 29, 30, 29, 31),
        intArrayOf(31, 31, 32, 31, 31, 31, 30, 29, 30, 29, 30, 30),
        intArrayOf(31, 31, 32, 31, 31, 31, 30, 29, 30, 29, 30, 30),
        intArrayOf(31, 31, 32, 31, 31, 30, 30, 30, 29, 30, 30, 30),
        intArrayOf(31, 32, 31, 32, 30, 31, 30, 30, 29, 30, 30, 30), // 2085
        intArrayOf(30, 32, 31, 32, 31, 30, 30, 30, 29, 30, 30, 30),
        intArrayOf(31, 31, 32, 31, 31, 31, 30, 29, 30, 30, 30, 30),
        intArrayOf(30, 31, 32, 32, 30, 31, 30, 30, 29, 30, 30, 30),
        intArrayOf(30, 32, 31, 32, 31, 30, 30, 30, 29, 30, 30, 30),
        intArrayOf(30, 32, 31, 32, 31, 30, 30, 30, 29, 30, 30, 30), // 2090
        intArrayOf(31, 31, 32, 31, 31, 31, 30, 30, 29, 30, 30, 30),
        intArrayOf(30, 31, 32, 32, 31, 30, 30, 30, 29, 30, 30, 30),
        intArrayOf(30, 32, 31, 32, 31, 30, 30, 30, 29, 30, 30, 30),
        intArrayOf(31, 31, 32, 31, 31, 30, 30, 30, 29, 30, 30, 30),
        intArrayOf(31, 31, 32, 31, 31, 31, 30, 29, 30, 30, 30, 30), // 2095
    )
    private val MONTH_NAMES = arrayOf("बैशाख", "जेठ", "असार", "साउन", "भदौ", "असोज", "कात्तिक", "मंसिर", "पुस", "माघ", "फागुन", "चैत")
    private val DAY_NAMES = arrayOf("सोमबार", "मंगलबार", "बुधबार", "बिहिबार", "शुक्रबार", "शनिबार", "आइतबार") // Monday first, as java.time
    private val DIGITS = "०१२३४५६७८९"

    private fun nepali(n: Int) = n.toString().map { DIGITS[it - '0'] }.joinToString("")

    /** (year, month 1-12, day) in BS, or null outside the table. */
    fun of(date: LocalDate): Triple<Int, Int, Int>? {
        var left = ChronoUnit.DAYS.between(START, date)
        if (left < 0) return null
        for ((yi, months) in MONTHS.withIndex()) for ((mi, len) in months.withIndex()) {
            if (left < len) return Triple(FIRST_YEAR + yi, mi + 1, left.toInt() + 1)
            left -= len
        }
        return null
    }

    /** "आइतबार, २० मंसिर २०८३", or null outside the table. */
    fun label(date: LocalDate = LocalDate.now()): String? = of(date)?.let { (y, m, d) ->
        "${DAY_NAMES[date.dayOfWeek.value - 1]}, ${nepali(d)} ${MONTH_NAMES[m - 1]} ${nepali(y)}"
    }
}
