package io.github.valnrys.teambayes.data

import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * The phone's clock, in whatever time zone the phone is in **now**.
 *
 * `Clock.systemDefaultZone()` reads the zone once, when it's made. A ViewModel lives as
 * long as the app, so a clock made that way keeps the zone the app started in: fly to
 * another time zone (or have the phone change it) with the app open, and "today" and game
 * days would be worked out in the old zone. This clock asks for the zone on every use.
 *
 * Tests pass a fixed clock instead.
 */
object PhoneClock : Clock() {
    override fun getZone(): ZoneId = ZoneId.systemDefault()

    override fun instant(): Instant = Instant.now()

    override fun millis(): Long = System.currentTimeMillis()

    /** A clock fixed to [zone], as `Clock.withZone` requires; it no longer follows the phone. */
    override fun withZone(zone: ZoneId): Clock = system(zone)
}
