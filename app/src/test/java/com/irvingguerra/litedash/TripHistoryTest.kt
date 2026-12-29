package com.irvingguerra.litedash

import com.irvingguerra.litedash.feature.tpms.TireSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripHistoryTest {
    @Test
    fun aLegBecomesATripWithWallClockTimes() {
        // El viaje empezó a los 10 min de prendida la pantalla y su último punto fue a los 40; ahora van 50 min y son las 12:00.
        val leg = TripLeg(meters = 12_340.0, movingMs = 25 * 60_000L, startedAt = 10 * 60_000L, lastAt = 40 * 60_000L)
        val noon = 1_800_000_000_000L
        val trip = leg.finished(nowElapsed = 50 * 60_000L, nowWall = noon)!!
        assertEquals(noon - 40 * 60_000L, trip.start)
        assertEquals(noon - 10 * 60_000L, trip.end)
        assertEquals(12_340, trip.meters)
        val json = tripJson(trip)
        assertEquals(trip.start, json.getLong("s"))
        assertEquals(trip.end, json.getLong("e"))
        assertEquals(12.3, json.getDouble("km"), 0.0)
        assertEquals(25, json.getInt("min"))
    }

    @Test
    fun movingTheCarInTheGarageIsNotATrip() {
        assertNull(TripLeg().finished(1, 1))
        assertNull(TripLeg(meters = 120.0, movingMs = 5 * 60_000L, startedAt = 1, lastAt = 2).finished(10, 10))
        assertNull(TripLeg(meters = 900.0, movingMs = 20_000L, startedAt = 1, lastAt = 2).finished(10, 10))
    }

    @Test
    fun theLogKeepsTheNewestAndSkipsWhatItCannotRead() {
        val trips = List(TripLog.KEEP + 5) { PastTrip(it * 1_000L, it * 1_000L + 500, 1_000 + it, 60_000L) }
        val read = TripLog.decode(TripLog.encode(trips))
        assertEquals(TripLog.KEEP, read.size)
        assertEquals(trips.last(), read.last())
        assertEquals(trips[5], read.first())
        assertEquals(listOf(PastTrip(1, 2, 3, 4)), TripLog.decode("basura\n1,2,3,4\n9,2,3,4\n1,2,3\n1,x,3,4,5\n"))
        assertEquals(emptyList<PastTrip>(), TripLog.decode(""))
    }

    @Test
    fun dailySummariesCombineDistanceMovingTimeAndWeightedAverage() {
        val zone = java.util.TimeZone.getTimeZone("UTC")
        val day = java.util.Calendar.getInstance(zone).apply {
            set(2026, java.util.Calendar.DECEMBER, 29, 8, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val trips = listOf(
            PastTrip(day, day + 1_800_000, 10_000, 1_800_000),
            PastTrip(day + 3_600_000, day + 5_400_000, 20_000, 3_600_000),
            PastTrip(day - 86_400_000, day - 85_000_000, 5_000, 1_000_000),
        )
        val summaries = dailyTripSummaries(trips, zone)
        assertEquals(2, summaries.size)
        assertEquals(2, summaries[0].trips)
        assertEquals(30_000L, summaries[0].meters)
        assertEquals(5_400_000L, summaries[0].movingMs)
        assertEquals(20.0, summaries[0].averageKmh, 0.001)
        assertEquals(1, summaries[1].trips)
    }

    @Test
    fun tireReadingsGoByTheHour() {
        val hour = 3_600_000L
        val samples = listOf(TireSample(10 * hour + 1, 230f), TireSample(10 * hour + 60_000, 232f), TireSample(12 * hour + 5, 228.44f))
        assertEquals(listOf(10 * 3_600L to 231.0, 12 * 3_600L to 228.4), hourly(samples))
    }

    @Test
    fun tripsAreKeptOnlyWithTheSwitchOnAndAPhoneLinked() {
        // Auditoría 1.10.2: sin celular vinculado no se guarda nada (aunque el interruptor venga prendido de fábrica).
        assertTrue(keepsTripHistory(switchOn = true, phonePaired = true))
        assertFalse(keepsTripHistory(switchOn = true, phonePaired = false))
        assertFalse(keepsTripHistory(switchOn = false, phonePaired = true))
        assertFalse(keepsTripHistory(switchOn = false, phonePaired = false))
    }
}
