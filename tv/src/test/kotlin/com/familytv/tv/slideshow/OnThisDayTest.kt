package com.familytv.tv.slideshow

import com.familytv.shared.drive.DrivePhoto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class OnThisDayTest {
    private val zone = ZoneId.of("Asia/Jerusalem")

    private fun photo(taken: LocalDateTime?, added: LocalDateTime = LocalDateTime.of(2026, 12, 1, 12, 0)) = DrivePhoto(
        id = "id",
        name = "photo.jpg",
        mimeType = "image/jpeg",
        version = "1",
        albumName = null,
        takenAtMillis = taken?.atZone(zone)?.toInstant()?.toEpochMilli(),
        createdAtMillis = added.atZone(zone).toInstant().toEpochMilli(),
        ownerName = null,
        thumbnailLink = null,
    )

    private val today = LocalDate.of(2026, 12, 7)

    @Test
    fun sameDayEarlierYears() {
        assertEquals(1, OnThisDay.yearsAgo(photo(LocalDateTime.of(2025, 12, 7, 9, 30)), today, zone))
        assertEquals(10, OnThisDay.yearsAgo(photo(LocalDateTime.of(2016, 12, 7, 23, 59)), today, zone))
    }

    @Test
    fun notThisYearNorOtherDays() {
        assertNull(OnThisDay.yearsAgo(photo(LocalDateTime.of(2026, 12, 7, 8, 0)), today, zone))
        assertNull(OnThisDay.yearsAgo(photo(LocalDateTime.of(2025, 12, 6, 23, 59)), today, zone))
        assertNull(OnThisDay.yearsAgo(photo(LocalDateTime.of(2025, 12, 8, 0, 0)), today, zone))
    }

    @Test
    fun onlyTheDateTakenCounts() {
        // Added to Drive a year ago today, but no date taken: not a memory.
        assertNull(OnThisDay.yearsAgo(photo(null, added = LocalDateTime.of(2025, 12, 7, 12, 0)), today, zone))
    }

    @Test
    fun leapDayComesUpOnThe28th() {
        val leapDay = photo(LocalDateTime.of(2024, 2, 29, 12, 0))
        assertEquals(3, OnThisDay.yearsAgo(leapDay, LocalDate.of(2027, 2, 28), zone))
        assertNull(OnThisDay.yearsAgo(leapDay, LocalDate.of(2028, 2, 28), zone))
        assertEquals(4, OnThisDay.yearsAgo(leapDay, LocalDate.of(2028, 2, 29), zone))
    }
}
