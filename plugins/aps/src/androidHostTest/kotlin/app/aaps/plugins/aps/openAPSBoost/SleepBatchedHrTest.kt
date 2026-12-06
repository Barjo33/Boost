package app.aaps.plugins.aps.openAPSBoost

import app.aaps.core.data.model.HR
import app.aaps.plugins.aps.openAPSBoost.SleepStateDetector.SleepState
import app.aaps.plugins.aps.openAPSBoost.SleepStateDetector.State
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * A watch that sends one-minute HR samples in a batch every 5 min, 11 s after the loop runs (seen on a
 * Garmin in December 2026). When the detector runs, the newest sample is 5 min 38 s old, so the 5-min HR
 * window is empty on every cycle while the feed still counts as live. Before 6.4.1 neither the HR rule nor
 * the drought rule could then start sleep. Night 23:00 to 07:00, HR 55 at rest 60, no steps.
 */
class SleepBatchedHrTest {

    private val MIN = 60_000L
    private val T0 = 1_000_000_000_000L - 1_000_000_000_000L % MIN + 38_000L   // cycles at :38 s
    private val START_MIN = 23 * 60

    /** Samples every [spacingMin] min up to the last minute mark at least 5 min 38 s before [now]. */
    private fun storedSamples(now: Long, spacingMin: Int, bpm: Double = 55.0): List<HR> {
        val newest = (now - 5 * MIN - 38_000L) / MIN * MIN
        return (0 until 30 / spacingMin).map { HR(duration = 60_000, timestamp = newest - it * spacingMin * MIN, beatsPerMinute = bpm, device = "watch") }
    }

    /** Runs 3 h of cycles every [cycleMin] min; a batch lands every 5 min, 11 s after a cycle on the 5-min mark. */
    private fun lastResult(spacingMin: Int, cycleMin: Int = 5): SleepStateDetector.Result {
        var state = State()
        lateinit var r: SleepStateDetector.Result
        for (c in 0 until 180 / cycleMin) {
            val now = T0 + c * cycleMin * MIN
            val lastBatchCycle = T0 + (c * cycleMin / 5) * 5 * MIN
            r = SleepStateDetector.evaluate(
                state, SleepStateDetector.Inputs(
                    nowMs = now, minuteOfDay = ((START_MIN + c * cycleMin) % 1440), hrReadings = storedSamples(lastBatchCycle, spacingMin),
                    hrResting = 60, stepsLast15Min = 0, mlMealLikely = null,
                    nightStartMin = 23 * 60, nightEndMin = 7 * 60, stepsToday = 3000,
                    cycleSpacingMinutes = cycleMin.toDouble(), hrFeedPresent = true
                )
            )
            state = r.newState
            if (state.state == SleepState.SLEEPING) return r
        }
        return r
    }

    @Test fun `a batch that lands after the loop still confirms sleep`() {
        assertThat(lastResult(spacingMin = 1).newState.state).isEqualTo(SleepState.SLEEPING)
        assertThat(lastResult(spacingMin = 1).newState.sleepEntryReason).isEqualTo("hr")
    }

    @Test fun `with one-minute cycles the same batches still confirm sleep`() {
        // Four cycles in five see a batch already seen; it must still count for sleep.
        assertThat(lastResult(spacingMin = 1, cycleMin = 1).newState.state).isEqualTo(SleepState.SLEEPING)
    }

    @Test fun `a batch already seen does not add to the HR wake streak`() {
        val now = T0 + 100 * 5 * MIN
        fun inputs(at: Long) = SleepStateDetector.Inputs(
            nowMs = at, minuteOfDay = 2 * 60, hrReadings = storedSamples(now, spacingMin = 1, bpm = 80.0),
            hrResting = 60, stepsLast15Min = 0, mlMealLikely = null,
            nightStartMin = 23 * 60, nightEndMin = 7 * 60, stepsToday = 3000,
            cycleSpacingMinutes = 5.0, hrFeedPresent = true
        )
        val first = SleepStateDetector.evaluate(State(), inputs(now))
        assertThat(first.newState.hrHighStreak).isEqualTo(1)
        // A missed upload: the next cycle sees the same batch. 80 is above the wake floor of 75, but the streak holds.
        assertThat(SleepStateDetector.evaluate(first.newState, inputs(now + 2 * MIN)).newState.hrHighStreak).isEqualTo(1)
    }

    @Test fun `a sparse feed is not averaged back to its last sample`() {
        // One sample every 15 min is not a live feed: avgHr stays null and only the drought rule can start
        // sleep, as before 6.4.1.
        val r = lastResult(spacingMin = 15)
        assertThat(r.debug).contains("avgHr=null")
    }
}
