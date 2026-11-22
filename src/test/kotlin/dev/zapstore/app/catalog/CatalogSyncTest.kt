package dev.zapstore.app.catalog

import dev.zapstore.iolite.AppFilter
import dev.zapstore.iolite.AppRecord
import dev.zapstore.iolite.CatalogBundle
import dev.zapstore.iolite.CatalogImportException
import dev.zapstore.iolite.CatalogImportResult
import dev.zapstore.iolite.CatalogProgress
import dev.zapstore.iolite.CatalogRecord
import dev.zapstore.iolite.CatalogSyncResult
import dev.zapstore.iolite.RelayUrl
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogSyncTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val backend = FakeBackend(
        mutableListOf(record(1, ZAPSTORE_KEY), record(2, OTHER_KEY)),
    )
    private val mark = ActiveMark.InMemory()
    private var clock = at("2026-11-18", 9)
    private var counts = true

    @After
    fun stop() = scope.cancel()

    private fun sync() = CatalogSync(
        backend,
        scope,
        readInstalledApps = { emptyList() },
        bundledSnapshot = null,
        pinnedKey = ZAPSTORE_KEY,
        activeDays = ActiveDays(mark),
        countsUsage = { counts },
        now = { clock },
    )

    private fun CatalogSync.open() {
        request(opened = true)
        runBlocking { requestedSync?.join() }
    }

    private fun CatalogSync.ask() {
        request()
        runBlocking { requestedSync?.join() }
    }

    @Test
    fun `an open tells only Zapstore's catalog`() {
        val sync = sync()

        sync.open()

        assertEquals(listOf(Call(1, "dwm"), Call(2, "")), backend.calls)
    }

    @Test
    fun `a sync that is not an open sends nothing`() {
        val sync = sync()

        sync.ask()
        runBlocking { sync.sync() }

        assertEquals(listOf(Call(1, ""), Call(2, ""), Call(1, ""), Call(2, "")), backend.calls)
    }

    @Test
    fun `nothing is sent or skipped when counting is off`() {
        counts = false
        val sync = sync()
        clock = at("2026-11-18", 23) + 55 * 60_000
        sync.open()
        backend.calls.clear()

        // Inside the cooldown, a new day is no reason to sync.
        clock = at("2026-11-19", 0) + 5 * 60_000
        sync.open()

        assertEquals(emptyList<Call>(), backend.calls)
        assertNull(mark[1])
    }

    @Test
    fun `an open outside the cooldown is not told when counting is off`() {
        counts = false
        val sync = sync()

        sync.open()

        assertEquals(listOf(Call(1, ""), Call(2, "")), backend.calls)
        assertNull(mark.attempted(1))
    }

    @Test
    fun `the first open of a day skips the cooldown once`() {
        val sync = sync()
        clock = at("2026-11-18", 23) + 55 * 60_000
        sync.open()
        backend.calls.clear()

        clock = at("2026-11-19", 0) + 5 * 60_000
        sync.open()
        assertEquals(listOf(Call(1, "d"), Call(2, "")), backend.calls)
        backend.calls.clear()

        clock += 60_000
        sync.open()
        assertEquals(emptyList<Call>(), backend.calls)
    }

    @Test
    fun `an open inside the cooldown on the same day does not sync`() {
        val sync = sync()
        sync.open()
        backend.calls.clear()

        clock += 60_000
        sync.open()

        assertEquals(emptyList<Call>(), backend.calls)
    }

    @Test
    fun `a relay that keeps failing skips the cooldown once a day`() {
        val sync = sync()
        clock = at("2026-11-18", 23) + 55 * 60_000
        sync.open()
        backend.script[1L] = Outcome.TransportError
        backend.calls.clear()

        clock = at("2026-11-19", 0) + 5 * 60_000
        sync.open()
        sync.open()
        clock += 60_000
        sync.open()

        assertEquals(listOf(Call(1, "d"), Call(2, "")), backend.calls)
        assertNull(mark[1]?.takeIf { it.day == Periods.at(clock).day })
    }

    @Test
    fun `an answer counts even when the import then fails`() {
        backend.script[1L] = Outcome.AnswerThenFail
        val sync = sync()

        sync.open()
        assertNotNull(sync.status.value.error)
        assertEquals(Periods.at(clock), mark[1])
        backend.calls.clear()

        clock += HOUR_MS
        sync.open()

        assertEquals(Call(1, ""), backend.calls.first())
    }

    @Test
    fun `a transport error is not an answer`() {
        backend.script[1L] = Outcome.TransportError
        val sync = sync()

        sync.open()
        assertNull(mark[1])
        backend.calls.clear()

        clock += HOUR_MS
        sync.open()

        assertEquals(Call(1, "dwm"), backend.calls.first())
    }

    @Test
    fun `an open that arrives during a sync is reported by the next one`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        backend.hold = { entered.countDown(); release.await(10, TimeUnit.SECONDS) }
        val sync = sync()

        sync.request()
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        backend.hold = {}
        sync.request(opened = true)
        release.countDown()
        runBlocking { sync.requestedSync?.join() }
        assertEquals(listOf(Call(1, ""), Call(2, "")), backend.calls)
        backend.calls.clear()

        sync.request(force = true)
        runBlocking { sync.requestedSync?.join() }

        assertEquals(Call(1, "dwm"), backend.calls.first())
    }

    @Test
    fun `a catalog the user added is never told`() {
        val sync = sync()
        backend.catalogs.removeAt(0)

        sync.open()

        assertEquals(listOf(Call(2, "")), backend.calls)
    }

    @Test
    fun `removing a catalog forgets what it was told`() {
        val sync = sync()
        sync.open()
        assertNotNull(mark[1])

        runBlocking { sync.removeCatalog(1) }

        assertNull(mark[1])
        assertNull(mark.attempted(1))
    }

    @Test
    fun `a removed Zapstore catalog never skips the cooldown`() {
        val sync = sync()
        clock = at("2026-11-18", 23) + 55 * 60_000
        sync.open()
        runBlocking { sync.removeCatalog(1) }
        backend.calls.clear()

        clock = at("2026-11-19", 0) + 5 * 60_000
        sync.open()

        assertEquals(emptyList<Call>(), backend.calls)
    }

    private enum class Outcome { Answer, AnswerThenFail, TransportError }

    private data class Call(val catalogId: Long, val active: String)

    private class FakeBackend(val catalogs: MutableList<CatalogRecord>) : CatalogBackend {
        val calls = java.util.Collections.synchronizedList(mutableListOf<Call>())
        val script = HashMap<Long, Outcome>()
        @Volatile var hold: () -> Unit = {}

        override fun syncCatalog(
            catalogId: Long,
            useOnion: Boolean,
            endpoint: RelayUrl?,
            client: String,
            active: String,
            onResponse: () -> Unit,
            progress: CatalogProgress,
        ): CatalogSyncResult {
            calls += Call(catalogId, active)
            hold()
            when (script[catalogId] ?: Outcome.Answer) {
                Outcome.Answer -> onResponse()
                Outcome.AnswerThenFail -> {
                    onResponse()
                    throw CatalogImportException("bundle does not verify")
                }
                Outcome.TransportError -> throw IOException("connection refused")
            }
            return CatalogSyncResult(imported = null, bytes = 0)
        }

        override fun catalogs() = catalogs.toList()
        override fun allCatalogs() = catalogs.toList()
        override suspend fun ensureCatalogRelays(catalog: CatalogRecord) = catalog
        override suspend fun removeCatalog(id: Long) = catalogs.removeAll { it.id == id }
        override fun needsDefaultCatalog() = false
        override fun appCount() = 0
        override fun observeApps(filter: AppFilter): Flow<List<AppRecord>> = emptyFlow()
        override fun bundleSigner(bundle: CatalogBundle): String? = null
        override fun seedDefaultCatalog(pubkey: String, endpoint: RelayUrl): CatalogRecord? = null
        override fun importBundledSnapshot(
            catalogId: Long,
            bundled: CatalogBundle,
            endpoint: RelayUrl,
            progress: CatalogProgress,
        ): CatalogImportResult? = null

        override suspend fun addCatalog(pubkey: String, hints: Set<RelayUrl>, client: String, useOnion: Boolean): CatalogRecord =
            error("not used")

        override fun wipeLocalData() = Unit
    }

    private companion object {
        const val ZAPSTORE_KEY = "44dc0ab0606436c14454d7ecf3581b7b4f1b48857fd9851896a07dcf2b72b2bb"
        val OTHER_KEY = "aa".repeat(32)
        const val HOUR_MS = 3_600_000L

        fun at(date: String, hour: Int = 12) =
            LocalDate.parse(date).atStartOfDay().plusHours(hour.toLong()).toInstant(ZoneOffset.UTC).toEpochMilli()

        fun record(id: Long, key: String) = CatalogRecord(
            id = id,
            relayUrl = null,
            relays = emptyList(),
            position = (id - 1).toInt(),
            isPrivate = false,
            manifestPubkey = key,
            epoch = 1,
        )
    }
}
