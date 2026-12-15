package org.uci.proxy.core.settings

import org.uci.proxy.core.data.StoredNameServiceStatusRepository
import org.uci.proxy.core.model.NameOutcome
import org.uci.proxy.core.model.NameServiceStatus
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import org.uci.proxy.core.fakes.MutableClock

class NameServiceStatusTest {
    private val store = InMemoryKeyValueStore()
    private val clock = MutableClock(1_700_000_000_000L)

    private fun repository() = StoredNameServiceStatusRepository(store, clock)

    @Test
    fun `nothing is known at first`() {
        assertTrue(repository().statuses.value.isEmpty())
    }

    @Test
    fun `the last result of each service is kept with its time`() {
        val repository = repository()

        repository.report("sslip", NameOutcome.REFUSED)
        clock.advance(5_000.milliseconds)
        repository.report("nip", NameOutcome.WORKED)

        assertEquals(NameServiceStatus(NameOutcome.REFUSED, 1_700_000_000_000L), repository.statuses.value["sslip"])
        assertEquals(NameServiceStatus(NameOutcome.WORKED, 1_700_000_005_000L), repository.statuses.value["nip"])
    }

    @Test
    fun `results survive a restart`() {
        repository().report("sslip", NameOutcome.WORKED)

        assertEquals(NameOutcome.WORKED, repository().statuses.value["sslip"]?.outcome)
    }

    @Test
    fun `a different result replaces the previous one at once`() {
        val repository = repository()
        repository.report("sslip", NameOutcome.WORKED)

        clock.advance(1_000.milliseconds)
        repository.report("sslip", NameOutcome.REFUSED)

        assertEquals(NameOutcome.REFUSED, repository.statuses.value["sslip"]?.outcome)
    }

    @Test
    fun `the same result in quick succession does not rewrite the store`() {
        val repository = repository()
        repository.report("sslip", NameOutcome.WORKED)
        val first = store.values[StoredNameServiceStatusRepository.KEY]

        clock.advance(10_000.milliseconds)
        repository.report("sslip", NameOutcome.WORKED)

        assertEquals(first, store.values[StoredNameServiceStatusRepository.KEY])
        assertEquals(1_700_000_000_000L, repository.statuses.value["sslip"]?.atMillis, "la hora no se mueve")
    }

    @Test
    fun `the same result a minute later refreshes the time`() {
        val repository = repository()
        repository.report("sslip", NameOutcome.WORKED)

        clock.advance(StoredNameServiceStatusRepository.MIN_REFRESH_MS.milliseconds)
        repository.report("sslip", NameOutcome.WORKED)

        assertEquals(clock.epochMillis, repository.statuses.value["sslip"]?.atMillis)
    }

    @Test
    fun `a stored value that makes no sense is ignored`() {
        store.putString(StoredNameServiceStatusRepository.KEY, "no es json")

        assertTrue(repository().statuses.value.isEmpty())
    }
}
