package io.github.valnrys.teambayes.data

import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PhoneClock] follows the phone's time zone as it changes, unlike `Clock.systemDefaultZone()`. */
class PhoneClockTest {

    private val original = TimeZone.getDefault()

    @After
    fun restoreTheZone() = TimeZone.setDefault(original)

    @Test
    fun readsTheZoneEachTime() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        val clock = PhoneClock
        assertEquals(ZoneId.of("Europe/London"), clock.zone)

        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo")) // the phone travelled
        assertEquals(ZoneId.of("Asia/Tokyo"), clock.zone)
    }

    @Test
    fun tellsTheRealTime() {
        val before = System.currentTimeMillis()
        val now = PhoneClock.millis()
        assertTrue(now >= before && now - before < 5_000)
        assertTrue(PhoneClock.instant().toEpochMilli() >= now)
    }

    @Test
    fun withZoneFixesTheZone() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        assertEquals(tokyo, PhoneClock.withZone(tokyo).zone)
    }
}
