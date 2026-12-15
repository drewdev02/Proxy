package org.uci.proxy.core.quota

import org.uci.proxy.core.model.QuotaSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QuotaAlertPolicyTest {
    private val settings = QuotaSettings(alerts = listOf(50, 75, 90), pauseAtLimit = true)

    private fun evaluate(percent: Double, alerted: Set<Int> = emptySet(), overLimitAllowed: Boolean = false, settings: QuotaSettings = this.settings) =
        QuotaAlertPolicy.evaluate(percent, alerted, settings, overLimitAllowed)

    @Test
    fun `below every threshold nothing is said`() {
        val decision = evaluate(40.0)

        assertNull(decision.alert)
        assertEquals(emptySet(), decision.alerted)
        assertFalse(decision.paused)
    }

    @Test
    fun `crossing several thresholds at once alerts only the highest`() {
        val decision = evaluate(92.0)

        assertEquals(90, decision.alert)
        assertEquals(setOf(50, 75, 90), decision.alerted)
    }

    @Test
    fun `a threshold already alerted is not alerted again while above it`() {
        val decision = evaluate(76.0, alerted = setOf(50, 75))

        assertNull(decision.alert)
        assertEquals(setOf(50, 75), decision.alerted)
    }

    @Test
    fun `a threshold is armed again only after dropping the margin below it`() {
        assertEquals(setOf(50, 75), evaluate(71.0, alerted = setOf(50, 75)).alerted)
        assertEquals(setOf(50), evaluate(70.0, alerted = setOf(50, 75)).alerted)
        assertEquals(75, evaluate(75.0, alerted = setOf(50)).alert)
    }

    @Test
    fun `reaching the limit pauses only when asked`() {
        assertTrue(evaluate(90.0).paused)
        assertFalse(evaluate(90.0, settings = settings.copy(pauseAtLimit = false)).paused)
        assertFalse(evaluate(89.9).paused)
    }

    @Test
    fun `connecting anyway lifts the pause until usage drops below the resume threshold`() {
        val over = evaluate(95.0, overLimitAllowed = true)
        assertTrue(over.overLimitAllowed)
        assertFalse(over.paused)

        val dropped = evaluate(QuotaSettings.RESUME_THRESHOLD - 0.1, overLimitAllowed = true)
        assertFalse(dropped.overLimitAllowed)
        assertFalse(dropped.paused)
    }
}
