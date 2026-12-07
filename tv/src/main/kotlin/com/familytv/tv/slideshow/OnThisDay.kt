package com.familytv.tv.slideshow

import com.familytv.shared.drive.DrivePhoto
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId

/**
 * "לפני X שנים היום": photos taken on today's date in an earlier year. Only the date the photo
 * was taken counts; the date it was added to Drive says nothing about the memory.
 */
object OnThisDay {
    /** How many years ago [photo] was taken on this date, or null if it was not. */
    fun yearsAgo(photo: DrivePhoto, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Int? {
        val taken = photo.takenAtMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: return null
        if (taken.year >= today.year) return null
        val sameDay = taken.month == today.month && taken.dayOfMonth == today.dayOfMonth
        // A photo from 29 February comes up on the 28th in other years.
        val leapDay = taken.month == Month.FEBRUARY && taken.dayOfMonth == 29 &&
            today.month == Month.FEBRUARY && today.dayOfMonth == 28 && !today.isLeapYear
        return if (sameDay || leapDay) today.year - taken.year else null
    }
}
