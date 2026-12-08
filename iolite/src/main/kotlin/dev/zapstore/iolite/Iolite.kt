package dev.zapstore.iolite

import android.content.Context
import androidx.sqlite.SQLiteConnection
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The local-first Nostr client. Every event, whether it arrives in a catalog bundle or over a relay
 * socket, is verified, turned into rows by [IoliteStore], and committed; commits notify the observers
 * reading those tables. UI code reads records and never touches event JSON.
 */
@OptIn(FlowPreview::class)
class Iolite private constructor(
    internal val store: IoliteStore,
    private val importer: CatalogImporter,
    private val scope: CoroutineScope,
    private val job: Job,
    private val databasePath: String,
    private val http: HttpTransport?,
    private val pool: RelayPool?,
    private val config: IoliteConfig,
    private val device: DeviceProfile,
    private val deviceSigner: LocalSigner?,
    private val writeRelays: Set<RelayUrl>,
    private val nowMillis: () -> Long,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val ingestContext = IngestContext(device, deviceSigner, config.relayMonitors)
    private val pendingIngest = ArrayList<Event>()
    private val socialGate = SocialGate(config.social)

    /** Whether social reads are on. See [setSocial]. */
    val socialEnabled: StateFlow<Boolean> get() = socialGate.enabled

    // Publish queue routing, in memory: rows survive restarts, these are rebuilt from them.
    private val requestedRelays = ConcurrentHashMap<String, Set<RelayUrl>>()
    private val sentTo = ConcurrentHashMap<String, MutableSet<RelayUrl>>()
    private val publishAcks = ConcurrentHashMap<String, MutableSet<RelayUrl>>()
    private val mining = ConcurrentHashMap.newKeySet<String>()

    // NIP-65 lists and NIP-66 reports being fetched, so concurrent queries ask once.
    /** Authors whose kind 10002 is being fetched; reads routed by them hold their window open. */
    private val relayListsInFlight = MutableStateFlow<Set<String>>(emptySet())
    private val reportCandidates = MutableStateFlow<Set<RelayUrl>>(emptySet())
    private val reportsRequested = ConcurrentHashMap<RelayUrl, Long>()

    // --- catalog listings (local only; catalogs are synced, never queried over sockets) -----------

    fun observeApps(filter: AppFilter = AppFilter()): Flow<List<AppRecord>> = observe(APP_TABLES) { it.apps(filter) }

    fun observeApp(appId: String): Flow<AppRecord?> = observe(APP_TABLES) { it.app(appId) }

    /** Stacks shipped by the catalogs signed by [authors] that match [query], best match first. Local only. See [searchStacks]. */
    fun observeStackMatches(authors: List<String>, query: String, limit: Int): Flow<List<StackRecord>> =
        observe(setOf(Table.Stacks)) { searchStacks(it.catalogStacks(authors), query, limit) }

    /** Developers whose stored profile name or npub holds [query], best match first, as hex keys. See [IoliteStore.developers]. */
    fun observeDevelopers(query: String, limit: Int): Flow<List<String>> =
        observe(APP_TABLES + Table.Profiles) { it.developers(query, limit) }

    fun apps(filter: AppFilter = AppFilter()): List<AppRecord> = store.apps(filter)

    /**
     * How many listings the catalogs show. An unfiltered [apps] list is tens of MB for a full catalog,
     * so read this when only the size matters.
     */
    fun appCount(): Int = store.appCount()

    fun observeAppCount(): Flow<Int> = observe(APP_TABLES) { it.appCount() }

    fun app(appId: String): AppRecord? = store.app(appId)

    /** The proof behind [AppRecord.proofPubkey], for the NIP-C1 check against the downloaded APK. */
    fun proof(app: AppRecord): CertificateProof? {
        val owner = app.proofPubkey ?: return null
        val hash = app.certificateHash ?: return null
        return store.proof(app.catalogId, hash, owner)
    }

    fun catalogs(): List<CatalogRecord> = store.selectedCatalogs()

    fun allCatalogs(): List<CatalogRecord> = store.allCatalogs()

    fun defaultCatalog(): CatalogRecord = selectedCatalog() ?: error("default catalog is missing")

    fun selectedCatalog(): CatalogRecord? = store.selectedCatalogs().firstOrNull()

    fun observeCatalogs(): Flow<List<CatalogRecord>> = observe(setOf(Table.Catalogs)) { it.selectedCatalogs() }

    // --- the user's catalogs ------------------------------------------------------------------------
    // A catalog is its key. The selected ones are an ordered list: where two list the same app, the
    // first supplies it. The list is the device's kind 10067, so a restored key brings it back.

    /** The key that signed [bundle]'s manifest, or null when it is not a valid bundle. Reads only the manifest. */
    fun bundleSigner(bundle: CatalogBundle): String? = importer.manifestSigner(bundle)

    fun bundleSigner(bundle: ByteArray): String? = importer.manifestSigner(bundle)

    /**
     * Makes the bundled catalog the only one on the list, once. Does nothing when the list was ever
     * decided, even to leave it empty, or when a catalog is stored. Returns the catalog it added.
     */
    fun seedDefaultCatalog(bundled: CatalogBundle, endpoint: RelayUrl): CatalogRecord? {
        checkOpen()
        val key = bundleSigner(bundled) ?: return null
        return store.seedCatalog(key, endpoint)
    }

    /** [seedDefaultCatalog] for a catalog known only by its key: every bundle imported into it must be signed by [pubkey]. */
    fun seedDefaultCatalog(pubkey: String, endpoint: RelayUrl): CatalogRecord? {
        checkOpen()
        val key = pubkey.lowercase()
        require(Hex.isHex(key, 64)) { "catalog key must be 32-byte hex" }
        return store.seedCatalog(key, endpoint)
    }

    /** True when the list was never decided and no catalog is stored. */
    fun needsDefaultCatalog(): Boolean = !store.catalogListDecided() && store.allCatalogs().isEmpty()

    /**
     * Where the catalog [pubkey] lives: the `r` tags of its own kind 10067, read from [hints], then
     * from the outbox relays of its kind 10002. Null when none of them has it.
     */
    suspend fun resolveCatalog(pubkey: String, hints: Set<RelayUrl> = emptySet()): List<RelayUrl>? {
        checkOpen()
        val key = pubkey.lowercase()
        suspend fun addressesAt(relays: Set<RelayUrl>): List<RelayUrl>? {
            if (relays.isEmpty()) return null
            val filter = Filter(authors = listOf(key), kinds = listOf(Kinds.CatalogRelayList), limit = 1)
            val event = fetch(listOf(filter), relays, config.relayListTimeout)
                .filter { it.kind == Kinds.CatalogRelayList && it.pubkey == key }
                .maxByOrNull { it.createdAt } ?: return null
            return event.tagValues("r").mapNotNull { it.relayUrlOrNull() }.distinct().takeIf { it.isNotEmpty() }
        }
        addressesAt(hints)?.let { return it }
        val indexers = config.indexerRelays.ifEmpty { writeRelays }
        if (indexers.isEmpty()) return null
        val list = fetch(listOf(Filter(authors = listOf(key), kinds = listOf(Kinds.RelayList), limit = 1)), indexers, config.relayListTimeout)
            .filter { it.kind == Kinds.RelayList && it.pubkey == key }
            .maxByOrNull { it.createdAt } ?: return null
        val outboxes = Mailboxes.parse(list.tags).outboxes.take(config.maxRelaysPerUser).toSet()
        return addressesAt(outboxes - hints)
    }

    /**
     * Fills in the addresses of a catalog that arrived on a restored list with only its key. Throws
     * [CatalogImportException] when they cannot be found; the catalog stays listed and is tried again.
     */
    suspend fun ensureCatalogRelays(catalog: CatalogRecord): CatalogRecord {
        if (catalog.relays.isNotEmpty()) return catalog
        val key = catalog.manifestPubkey ?: return catalog
        val relays = resolveCatalog(key, catalog.hints.toSet())
            ?: throw CatalogImportException("catalog ${key.toNpub()} was not found")
        store.setCatalogRelays(catalog.id, relays)
        return store.catalog(catalog.id) ?: catalog
    }

    /**
     * Adds the catalog [pubkey] to the end of the list and publishes the list. Its addresses are found,
     * then a full bundle (`from=0`) is pulled and must be signed by [pubkey]; only then is the catalog
     * stored, with that bundle imported. A key nobody serves, or one whose relays give no valid bundle,
     * is refused with [CatalogImportException] and nothing changes. [client] is the `v` query and
     * [useOnion] prefers a Tor address. Returns the stored catalog, which is already selected, when it
     * was on the list.
     */
    suspend fun addCatalog(
        pubkey: String,
        hints: Set<RelayUrl> = emptySet(),
        client: String = "",
        useOnion: Boolean = false,
    ): CatalogRecord {
        checkOpen()
        val key = pubkey.lowercase()
        require(Hex.isHex(key, 64)) { "catalog key must be 32-byte hex" }
        store.catalogByPubkey(key)?.takeIf { it.position != null }?.let { return it }
        val relays = resolveCatalog(key, hints) ?: throw CatalogImportException("no catalog was found for ${key.toNpub()}")
        return addCatalogAt(key, relays, hints, client, useOnion)
    }

    /** The bundle check and the storing behind [addCatalog], once the catalog's [relays] are known. */
    internal suspend fun addCatalogAt(
        key: String,
        relays: List<RelayUrl>,
        hints: Set<RelayUrl>,
        client: String,
        useOnion: Boolean,
    ): CatalogRecord {
        val catalog = withContext(Dispatchers.IO) {
            withDownload { file ->
                pullFirstBundle(key, relays, client, useOnion, file)
                val stored = store.addCatalog(key, relays, hints.toList())
                try {
                    importCatalogUpdate(stored.id, CatalogBundle.of(file))
                } catch (failure: Exception) {
                    store.removeCatalog(stored.id)
                    throw if (failure is CatalogImportException) failure else CatalogImportException(failure.message ?: "bundle was not accepted")
                }
                stored
            }
        }
        publishCatalogList()
        return store.catalog(catalog.id) ?: catalog
    }

    /** Downloads into [into] the first full bundle any of [relays] serves that [key] signed. Throws [CatalogImportException] when none does. */
    private fun pullFirstBundle(key: String, relays: List<RelayUrl>, client: String, useOnion: Boolean, into: File) {
        val httpClient = http ?: throw CatalogImportException("HTTP transport is required to check a catalog")
        val ordered = relays.sortedBy { relay -> if (relay.isOnion == useOnion) 0 else 1 }
        val failures = mutableListOf<String>()
        for (relay in ordered) {
            try {
                val response = httpClient.download(relay.bundleUrl(0, client), emptyMap(), into, config.maxCompressedBytes)
                when {
                    response.status != 200 -> failures += "${relay.url}: HTTP ${response.status}"
                    into.length() == 0L -> failures += "${relay.url}: empty bundle"
                    importer.manifestSigner(CatalogBundle.of(into)) != key -> failures += "${relay.url}: bundle is not signed by ${key.toNpub()}"
                    else -> return
                }
            } catch (failure: Exception) {
                failures += "${relay.url}: ${failure.message ?: failure::class.simpleName}"
            }
        }
        throw CatalogImportException("no bundle from catalog ${key.toNpub()} (${failures.joinToString("; ")})")
    }

    /** Removes the catalog and what was downloaded from it, then publishes the list. False when it is not stored. */
    suspend fun removeCatalog(id: Long): Boolean {
        checkOpen()
        if (!store.removeCatalog(id)) return false
        publishCatalogList()
        return true
    }

    /**
     * Publishes the selected catalogs as the device's kind 10067. Without a device key the list lives
     * on this phone only.
     */
    suspend fun publishCatalogList(): Event? {
        val signer = deviceSigner ?: return null
        val (tags, content) = store.catalogRelayListTemplate(signer)
        return publish(Kinds.CatalogRelayList, tags, content, signer)
    }

    fun importCatalogUpdate(catalogId: Long, bundle: ByteArray, endpoint: RelayUrl? = null): CatalogImportResult =
        importCatalogUpdate(catalogId, CatalogBundle.of(bundle), endpoint)

    fun importCatalogUpdate(catalogId: Long, bundle: CatalogBundle, endpoint: RelayUrl? = null): CatalogImportResult {
        checkOpen()
        return importer.importBundle(catalogId, bundle, endpoint)
    }

    /**
     * Imports [bundled] into the catalog when it is missing or still at epoch 0. No network: this is the
     * snapshot that ships in the APK, so a phone that has never been online can show a catalog. Returns
     * null when the catalog already has an epoch and nothing was imported. [syncCatalog] does this first
     * on its own; call it directly to seed a catalog before the network is allowed.
     */
    fun importBundledSnapshot(
        catalogId: Long,
        bundled: CatalogBundle,
        endpoint: RelayUrl? = null,
        progress: CatalogProgress = CatalogProgress.NONE,
    ): CatalogImportResult? {
        checkOpen()
        val existing = store.catalog(catalogId)
        if (existing != null && existing.epoch != 0L) return null
        progress.importing()
        val seeded = importCatalogUpdate(catalogId, bundled, endpoint)
        config.log.log("catalog $catalogId seeded from the bundled snapshot, epoch ${seeded.to}", null)
        return seeded
    }

    /**
     * Imports [bundled] when the catalog is missing or still at epoch 0, then fetches the next epoch.
     * With no bundle and no stored relays, fetches `GET /v1/bundle?from=0` from [endpoint] and imports
     * that body. Both bodies go through [importCatalogUpdate]. [CatalogSyncResult.imported] is null on
     * HTTP 304 when nothing was imported. A catalog-key kind 10067 in a bundle replaces the stored
     * relays. [endpoint] is stored only when that event is absent and the catalog has no relays.
     * Otherwise each stored relay is tried in turn, then [endpoint], so one dead or mistyped address in
     * the catalog's kind 10067 cannot cut the phone off. [useOnion] tries stored Tor endpoints first.
     * [client] is the Zapstore version sent as the `v` query, and [active] is `d`, `dw`, `dm` or `dwm`, sent
     * as `t`. Empty omits either. [active] goes to the relays in turn until one answers with HTTP 200 or
     * 304, and [onResponse] hears that first confirmed answer, so a relay that served the request is not
     * asked again while a transport error or proxy/server failure (429/5xx) still tries the next relay or
     * next open. [progress] hears the download and then the import.
     */
    fun syncCatalog(
        catalogId: Long = defaultCatalog().id,
        transport: HttpTransport? = http,
        useOnion: Boolean = false,
        bundled: CatalogBundle? = null,
        endpoint: RelayUrl? = null,
        client: String = "",
        active: String = "",
        onResponse: () -> Unit = {},
        progress: CatalogProgress = CatalogProgress.NONE,
    ): CatalogSyncResult {
        checkOpen()
        val httpClient = transport ?: throw IllegalStateException("HTTP transport is required for catalog sync")
        val seeded = bundled?.let { importBundledSnapshot(catalogId, it, endpoint, progress) }
        var answered = false
        val answer = {
            if (!answered) {
                answered = true
                onResponse()
            }
        }
        val catalog = store.catalog(catalogId)
        if (catalog == null || catalog.relays.isEmpty()) {
            val relay = endpoint ?: throw CatalogImportException("catalog relay is missing")
            return fetchCatalogUpdate(catalogId, httpClient, relay.bundleUrl(0, client, active), seeded = null, endpoint = relay, onResponse = answer, progress = progress)
        }
        val candidates = (catalog.syncRelays(useOnion) + listOfNotNull(endpoint)).distinct()
        val failures = mutableListOf<Exception>()
        for (relay in candidates) {
            try {
                val url = relay.bundleUrl(catalog.epoch, client, if (answered) "" else active)
                val result = fetchCatalogUpdate(catalogId, httpClient, url, seeded = seeded, endpoint = null, onResponse = answer, progress = progress)
                val epochs = result.imported?.takeIf { it !== seeded }?.let { "epoch ${it.from} to ${it.to}" }
                    ?: "epoch ${catalog.epoch} unchanged"
                config.log.log("catalog $catalogId $epochs from ${relay.url}${if (failures.isEmpty()) "" else " after ${failures.size} failed"}", null)
                return result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failures += failure
                config.log.log("catalog $catalogId relay ${relay.url} failed", failure)
            }
        }
        failures.singleOrNull()?.let { throw it }
        throw CatalogImportException(
            candidates.zip(failures).joinToString("; ") { (relay, failure) -> "${relay.url}: ${failure.message ?: failure::class.simpleName}" },
        )
    }

    /** GETs [url] into a file and imports a 200 from there, so the bundle never sits in memory. */
    private fun fetchCatalogUpdate(
        catalogId: Long,
        transport: HttpTransport,
        url: String,
        seeded: CatalogImportResult?,
        endpoint: RelayUrl?,
        onResponse: () -> Unit,
        progress: CatalogProgress = CatalogProgress.NONE,
    ): CatalogSyncResult = withDownload { file ->
        val response = transport.download(url, emptyMap(), file, config.maxCompressedBytes, progress::downloading)
        if (response.status == 200 || response.status == 304) onResponse()
        val body = response.body
        val bytes = if (response.status == 200) file.length() else (body?.size ?: 0).toLong()
        when (response.status) {
            304 -> CatalogSyncResult(imported = seeded, bytes = seeded?.bytes ?: bytes)
            200 -> CatalogSyncResult(
                imported = if (bytes == 0L) {
                    throw CatalogImportException("empty catalog update")
                } else {
                    progress.importing()
                    importCatalogUpdate(catalogId, CatalogBundle.of(file), endpoint)
                },
                bytes = bytes,
            )
            400 -> throw CatalogImportException(
                response.headers["X-Reason"]
                    ?: body?.toString(Charsets.UTF_8)?.trim()?.take(200)?.ifEmpty { null }
                    ?: "catalog protocol error",
            )
            else -> throw CatalogImportException("catalog update failed with HTTP ${response.status}")
        }
    }

    /** Runs [block] with a fresh file for a downloaded bundle and deletes it afterwards. */
    private fun <T> withDownload(block: (File) -> T): T {
        val dir = downloadsDir(databasePath).apply { mkdirs() }
        val file = File.createTempFile("bundle-", ".tar.zst", dir)
        try {
            return block(file)
        } finally {
            file.delete()
        }
    }

    /** Avatar WebP from the catalog bundle, keyed by hex pubkey. Absent until that profile is sealed. */
    fun avatarFile(pubkey: String): File = store.avatarFile(pubkey)

    /**
     * Turns social reads on or off, at once and for sessions already open. Off, no query routes by NIP-65,
     * no relay list or report is fetched, no publish goes to anyone's inbox, and comments, zaps, other
     * people's stacks, relay lists and reports are dropped as they arrive. Stored rows are not touched;
     * see [wipeSocial].
     */
    fun setSocial(enabled: Boolean) {
        checkOpen()
        socialGate.set(enabled)
    }

    /**
     * Deletes what social reads stored, and queued events the device key did not sign. Call after
     * `setSocial(false)` so nothing refills the tables. Stacks signed by [keepStackAuthors] (the catalogs)
     * and by the device key stay, as do all profiles.
     */
    fun wipeSocial(keepStackAuthors: Collection<String>) {
        checkOpen()
        val devicePubkey = deviceSigner?.publicKey
        store.wipeSocial(keepStackAuthors + listOfNotNull(devicePubkey), devicePubkey)
        val queued = store.pendingPublishes().mapTo(HashSet()) { it.id }
        requestedRelays.keys.retainAll(queued)
    }

    fun wipeLocalData() {
        checkOpen()
        store.wipe()
        val parent = File(databasePath).parentFile
        listOf("icons", "avatars").forEach { name ->
            val dir = File(parent, name)
            dir.deleteRecursively()
            dir.mkdirs()
        }
    }

    // --- typed queries -----------------------------------------------------------------------------

    /**
     * Runs [query] under [options]. The flow re-emits after every commit touching the query's tables and
     * completes only when the collector cancels, so scope it to the screen that shows it. While social is
     * off, [QueryOptions.whenSocialOff] decides what the read does, and it follows the switch as it flips.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun <T> query(query: Query<T>, options: QueryOptions = QueryOptions.local()): Flow<QueryState<T>> {
        val off = options.whenSocialOff
        if (off == WhenSocialOff.Unchanged) return read(query, options)
        return socialGate.enabled.flatMapLatest { on -> read(query, if (on) options else off.appliedTo(options)) }
    }

    private fun <T> read(query: Query<T>, options: QueryOptions): Flow<QueryState<T>> = channelFlow {
        if (closed.get()) return@channelFlow
        val status = if (options.isRemote) relayWork(query, options) else MutableStateFlow(SessionStatus(settled = true))
        // Remote-only shows [Query.empty] until a commit lands after the query starts.
        var showStored = options.sourceMode != SourceMode.Remote
        // The first change is the subscription itself, not a commit.
        val commits = store.changes(query.tables).withIndex().map { it.index > 0 }
        val relayChanges = status.drop(1).map { false }
        // SQLite is re-read on every emission, so a settled status never outruns the commit before it.
        merge(commits, relayChanges).collect { committed ->
            if (closed.get()) return@collect
            if (committed) showStored = true
            val current = status.value
            val items = if (showStored) query.read(store, deviceSigner) else query.empty
            send(QueryState(items, current.relays, current.settled))
        }
    }.buffer(Channel.CONFLATED).flowOn(Dispatchers.IO)

    /** Relay path for events obtained outside the pool (push, share sheet, tests). Returns rows changed. */
    fun ingest(events: List<Event>): Int {
        checkOpen()
        return store.ingest(events.filter(::admitted), ingestContext)
    }

    private fun admitted(event: Event): Boolean = socialGate.admits(event, deviceSigner?.publicKey)

    // --- publishing --------------------------------------------------------------------------------

    suspend fun publish(
        kind: Int,
        tags: List<List<String>>,
        content: String,
        signer: Signer,
        createdAt: Long = nowMillis() / 1_000,
        relays: Set<RelayUrl> = writeRelays,
    ): Event {
        checkOpen()
        val createdAt = afterStored(kind, signer.publicKey, tags, createdAt)
        val work = Pow.required(kind, content)
        val template = if (work > 0 && signer.publicKey != deviceSigner?.publicKey) {
            withContext(Dispatchers.Default) { Pow.mine(signer.publicKey, createdAt, kind, tags, content, work) }
        } else {
            tags
        }
        val event = signer.sign(createdAt, kind, template, content)
        requestedRelays[event.id] = relays
        store.commitPublish(event, ingestContext)
        return event
    }

    /**
     * Sends a finished event without storing it, such as a gift wrap. True once one relay in
     * [relays] accepts it; false when every relay refused or [timeout] passed.
     */
    suspend fun sendUnstored(event: Event, relays: Set<RelayUrl>, timeout: Duration = config.oneShotTimeout): Boolean {
        checkOpen()
        val relayPool = pool ?: return false
        if (relays.isEmpty()) return false
        val result = CompletableDeferred<Boolean>()
        val refused = ConcurrentHashMap.newKeySet<RelayUrl>()
        relayPool.publish(event, relays) { relay, accepted, _ ->
            if (accepted) result.complete(true)
            else if (refused.add(relay) && refused.size == relays.size) result.complete(false)
        }
        return withTimeoutOrNull(timeout) { result.await() } ?: false
    }

    /**
     * A replacement must be newer than what it replaces: on a same-second tie the lower id wins,
     * so two quick edits could keep the older one.
     */
    private fun afterStored(kind: Int, pubkey: String, tags: List<List<String>>, createdAt: Long): Long {
        if (kind == Kinds.CatalogRelayList) {
            // Replaceable with no `d`: the stored list is the device's own.
            val stored = store.catalogListUpdatedAt() ?: return createdAt
            return maxOf(createdAt, stored + 1)
        }
        val identifier = tags.firstOrNull { it.size > 1 && it[0] == "d" }?.get(1) ?: return createdAt
        val stored = store.storedCreatedAt(kind, pubkey, identifier) ?: return createdAt
        return maxOf(createdAt, stored + 1)
    }

    /**
     * Events straight from relays, not stored: for events the local tables do not keep, such as an
     * account-signed `zapstore-device-key-backup`. Returns once every relay sent EOSE, or at [timeout].
     */
    suspend fun fetch(filters: List<Filter>, relays: Set<RelayUrl>, timeout: Duration = config.oneShotTimeout): List<Event> {
        checkOpen()
        val relayPool = pool ?: return emptyList()
        if (relays.isEmpty()) return emptyList()
        val events = ConcurrentHashMap<String, Event>()
        val finished = ConcurrentHashMap.newKeySet<RelayUrl>()
        val done = CompletableDeferred<Unit>()
        fun finish(relay: RelayUrl) {
            if (finished.add(relay) && finished.size >= relays.size) done.complete(Unit)
        }
        val unsubscribe = relayPool.subscribe(
            id = "f" + Hex.encode(Crypto.randomBytes(4)),
            filters = filters,
            relays = relays,
            listener = object : SubscriptionListener {
                override fun onEvent(relay: RelayUrl, event: Event) {
                    if (filters.any { it.matches(event) } && event.verify()) events[event.id] = event
                }

                override fun onEose(relay: RelayUrl) = finish(relay)

                override fun onClosed(relay: RelayUrl, reason: String) {
                    if (!(reason.startsWith(AUTH_REQUIRED) && relayPool.canAuthenticate)) finish(relay)
                }

                override fun onConnectionError(relay: RelayUrl, reason: String) = finish(relay)
            },
        )
        try {
            withTimeoutOrNull(timeout) { done.await() }
        } finally {
            unsubscribe()
        }
        return events.values.sortedByDescending { it.createdAt }
    }

    /**
     * One NIP-47 request: sends [method] with [params] to the wallet and returns the `result`.
     * Uses NIP-44 when the wallet's info event offers it, else NIP-04. Nothing is stored.
     */
    suspend fun walletRequest(
        connection: NwcConnection,
        method: String,
        params: JSONObject,
        timeout: Duration = config.walletTimeout,
    ): JSONObject {
        checkOpen()
        val relayPool = pool ?: throw NwcException("OFFLINE", "relays are off")
        val secret = Hex.decode(connection.secret)
        val wallet = Hex.decode(connection.walletPubkey)
        val info = fetch(
            listOf(Filter(authors = listOf(connection.walletPubkey), kinds = listOf(Kinds.WalletInfo), limit = 1)),
            connection.relays,
            timeout = minOf(timeout, 5.seconds),
        )
        val nip44 = info.firstOrNull()?.tags?.any { it.firstOrNull() == "encryption" && "nip44_v2" in it.getOrNull(1).orEmpty() } == true
        val body = JSONObject().put("method", method).put("params", params).toString()
        val conversation = if (nip44) Nip44.conversationKey(secret, wallet) else null
        val content = conversation?.let { Nip44.encrypt(body, it) } ?: Nip04.encrypt(body, secret, wallet)
        val tags = buildList {
            add(listOf("p", connection.walletPubkey))
            if (nip44) add(listOf("encryption", "nip44_v2"))
        }
        val request = Event.sign(secret, System.currentTimeMillis() / 1_000, Kinds.WalletRequest, tags, content)
        val reply = CompletableDeferred<Event>()
        val sent = AtomicBoolean(false)
        val answer = Filter(authors = listOf(connection.walletPubkey), kinds = listOf(Kinds.WalletResponse), tags = mapOf("e" to listOf(request.id)))
        val unsubscribe = relayPool.subscribe(
            id = "w" + Hex.encode(Crypto.randomBytes(4)),
            filters = listOf(answer),
            relays = connection.relays,
            listener = object : SubscriptionListener {
                override fun onEvent(relay: RelayUrl, event: Event) {
                    if (answer.matches(event) && event.verify()) reply.complete(event)
                }

                override fun onEose(relay: RelayUrl) {
                    if (sent.compareAndSet(false, true)) relayPool.publish(request, connection.relays) { _, _, _ -> }
                }

                override fun onClosed(relay: RelayUrl, reason: String) = Unit

                override fun onConnectionError(relay: RelayUrl, reason: String) = Unit
            },
        )
        val event = try {
            withTimeoutOrNull(timeout) { reply.await() } ?: throw NwcException("TIMEOUT", "the wallet did not answer")
        } finally {
            unsubscribe()
        }
        val plain = conversation?.let { Nip44.decrypt(event.content, it) } ?: Nip04.decrypt(event.content, secret, wallet)
        val json = JSONObject(plain)
        json.optJSONObject("error")?.let { throw NwcException(it.optString("code", "OTHER"), it.optString("message")) }
        return json.optJSONObject("result") ?: JSONObject()
    }

    /**
     * Who ranks highest among the people [target] is followed by, as [source] sees the graph: one
     * Vertex DVM request (kind 5312) signed by [signer]. Returns up to [limit] pubkeys without [target].
     * Only an answer signed by [responder] counts, when it is set. Throws when Vertex answers with an
     * error or does not answer within [timeout]. Nothing is stored.
     */
    suspend fun reputation(
        relays: Set<RelayUrl>,
        source: String,
        target: String,
        signer: Signer,
        limit: Int = 7,
        timeout: Duration = config.oneShotTimeout,
        responder: String? = null,
    ): List<String> {
        checkOpen()
        val relayPool = pool ?: throw IllegalStateException("relays are off")
        val tags = listOf(
            listOf("param", "target", target),
            listOf("param", "source", source),
            listOf("param", "sort", "personalizedPagerank"),
            listOf("param", "limit", limit.toString()),
        )
        val request = signer.sign(nowMillis() / 1_000, Kinds.VerifyReputation, tags, "")
        val reply = CompletableDeferred<Event>()
        val sent = AtomicBoolean(false)
        val answer = Filter(
            authors = responder?.let(::listOf),
            kinds = listOf(Kinds.ReputationResponse, Kinds.DvmError),
            tags = mapOf("e" to listOf(request.id)),
        )
        val unsubscribe = relayPool.subscribe(
            id = "v" + Hex.encode(Crypto.randomBytes(4)),
            filters = listOf(answer),
            relays = relays,
            listener = object : SubscriptionListener {
                override fun onEvent(relay: RelayUrl, event: Event) {
                    if (answer.matches(event) && event.verify()) reply.complete(event)
                }

                override fun onEose(relay: RelayUrl) {
                    if (sent.compareAndSet(false, true)) relayPool.publish(request, relays) { _, _, _ -> }
                }

                override fun onClosed(relay: RelayUrl, reason: String) = Unit

                override fun onConnectionError(relay: RelayUrl, reason: String) = Unit
            },
        )
        val event = try {
            withTimeoutOrNull(timeout) { reply.await() } ?: throw IllegalStateException("Vertex did not answer")
        } finally {
            unsubscribe()
        }
        if (event.kind == Kinds.DvmError) {
            throw IllegalStateException(event.tags.firstOrNull { it.firstOrNull() == "status" }?.getOrNull(2) ?: "Vertex error")
        }
        val ranked = JSONArray(event.content)
        return (0 until ranked.length()).mapNotNull { ranked.optJSONObject(it)?.optString("pubkey")?.takeIf(String::isNotEmpty) }
            .filter { it != target }
            .take(limit)
    }

    /**
     * Which of [among] follow [target]: the authors of kind 3 lists that tag [target] with a `p`, kept when they
     * are in [among]. This is the check [reputation] cannot make for most people: Vertex bills the key that
     * asks, and a reader's own key has no credits. Relays cap one answer (purplepag.es at 500), so on a very
     * popular key this sees a sample of its followers. Nothing is stored.
     */
    suspend fun followersAmong(
        target: String,
        among: Set<String>,
        relays: Set<RelayUrl>,
        limit: Int,
        timeout: Duration = config.oneShotTimeout,
    ): List<String> {
        if (among.isEmpty()) return emptyList()
        val lists = fetch(listOf(Filter(kinds = listOf(Kinds.ContactList), tags = mapOf("p" to listOf(target)), limit = 500)), relays, timeout)
        return lists.asSequence()
            .map(Event::pubkey)
            .distinct()
            .filter { it != target && it in among }
            .take(limit)
            .toList()
    }

    /** The pubkeys [pubkey] follows, from the newest kind 3 on [relays]; empty when none was found. */
    suspend fun follows(pubkey: String, relays: Set<RelayUrl>, timeout: Duration = config.oneShotTimeout): Set<String> {
        val list = fetch(listOf(Filter(authors = listOf(pubkey), kinds = listOf(Kinds.ContactList), limit = 1)), relays, timeout)
            .filter { it.verify() }.maxByOrNull { it.createdAt } ?: return emptySet()
        return list.tags.filter { it.firstOrNull() == "p" && it.getOrNull(1)?.let { key -> Hex.isHex(key, 64) } == true }
            .map { it[1] }.toSet()
    }

    /** What the catalog says about who follows [publisher], or null when it sent nothing. */
    fun observeTrust(publisher: String): Flow<Trust?> = observe(setOf(Table.Profiles)) { it.trust(publisher) }

    /** Plaintext of a kind 30078 the device key signed, or null. */
    fun observeDevicePreference(identifier: String): Flow<String?> =
        observe(setOf(Table.Preferences)) { it.devicePreference(identifier, deviceSigner) }

    /** Publishes a device-private kind 30078, NIP-44 to the device key. */
    suspend fun publishDevicePreference(identifier: String, plaintext: String): Event {
        val signer = deviceSigner ?: error("device signer is required for $identifier")
        return publish(Kinds.Preferences, listOf(listOf("d", identifier)), signer.encryptToSelf(plaintext), signer)
    }

    /** App ids in a device-private app stack ([DeviceEvents.BOOKMARKS], [DeviceEvents.UPDATE_IGNORE]), stored order. */
    fun observeDeviceList(identifier: String): Flow<List<String>> = observe(setOf(Table.Stacks)) { store ->
        val signer = deviceSigner ?: return@observe emptyList()
        store.stacks(signer.publicKey, identifier, limit = 1, deviceSigner = signer)
            .firstOrNull()?.apps?.map { it.appId }?.distinct().orEmpty()
    }

    /**
     * Replaces a device-private app stack. Every entry is private, written as
     * `32267:<device-pubkey>:<app-id>` and encrypted to the device key; an empty list is still
     * encrypted, so the event stays private and carries its proof of work.
     */
    suspend fun setDeviceList(identifier: String, appIds: List<String>): Event {
        val signer = deviceSigner ?: error("device signer is required for $identifier")
        val tags = buildList {
            add(listOf("d", identifier))
            add(listOf("name", DeviceEvents.listName(identifier)))
            device.platforms.forEach { add(listOf("f", it)) }
        }
        val coordinates = appIds.distinct().map { "${Kinds.App}:${signer.publicKey}:$it" }
        return publish(Kinds.AppStack, tags, signer.encryptToSelf(JSONArray(coordinates).toString()), signer)
    }

    /**
     * Replaces one of [signer]'s public stacks with [apps] as `a` tags. When [description] is null, any
     * stored description is kept; when non-null, a non-blank trimmed value writes a `description` tag
     * and a blank value clears it. Content and tags this client does not model are kept. A stack with
     * no apps is hidden by every client.
     */
    suspend fun setStack(
        signer: Signer,
        identifier: String,
        name: String,
        apps: List<AppCoordinate>,
        description: String? = null,
    ): Event {
        val (stored, content) = store.storedStack(signer.publicKey, identifier) ?: (emptyList<List<String>>() to "")
        val descriptionTag = when {
            description == null -> stored.firstOrNull { it.firstOrNull() == "description" }
            description.isBlank() -> null
            else -> listOf("description", description.trim())
        }
        val tags = buildList {
            add(listOf("d", identifier))
            add(listOf("name", name))
            descriptionTag?.let(::add)
            apps.distinct().forEach { add(listOf("a", it.toString())) }
            device.platforms.forEach { add(listOf("f", it)) }
            addAll(EventRows.leftoverTags(stored, EventRows.STACK_MODELED_TAGS))
        }
        return publish(Kinds.AppStack, tags, content, signer)
    }

    suspend fun rehydrateCatalogRelayList(): Event =
        publishCatalogList() ?: error("device signer is required to rehydrate kind 10067")

    suspend fun rehydratePreferences(identifier: String, signer: Signer): Event {
        val (tags, content) = store.preferenceTemplate(identifier)
        return publish(Kinds.Preferences, tags, content, signer)
    }

    suspend fun rehydrateStack(identifier: String, signer: Signer): Event {
        val (tags, content) = store.stackTemplate(signer.publicKey, identifier, device, deviceSigner)
        return publish(Kinds.AppStack, tags, content, signer)
    }

    fun pendingPublishes(): List<Event> = store.pendingPublishes()

    // --- connectivity ------------------------------------------------------------------------------

    /** The network path changed: reconnect, and stop holding old failures against relays. */
    fun refreshConnections() {
        pool?.liveness?.networkChanged()
        pool?.refreshConnections()
    }

    /**
     * Sockets open only while enabled (the app is in the foreground). While disabled, failures do not
     * count against relay health; on enabling, relays that were failing get a clean slate.
     */
    fun setRelayTrafficEnabled(enabled: Boolean) {
        pool?.liveness?.setNetworkAvailable(enabled)
        pool?.setTrafficEnabled(enabled)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        flushIngest()
        pool?.close()
        pool?.liveness?.close()
        job.cancel()
        store.close()
        synchronized(openDatabases) { openDatabases.remove(databasePath) }
    }

    // --- internals ---------------------------------------------------------------------------------

    private fun checkOpen() = check(!closed.get()) { "Iolite is closed" }

    private fun <T> observe(tables: Set<Table>, read: (IoliteStore) -> T): Flow<T> =
        store.changes(tables).map { read(store) }.flowOn(Dispatchers.IO)

    /**
     * Starts a query's relay work in [this] scope and returns its status. The relay plan is a stream:
     * it is recomputed whenever relay lists, relay health, or NIP-66 reports change, and the session
     * applies each plan as it comes. Nothing waits for relay lists; until one arrives, its author is
     * read from the query's own relays.
     */
    private fun CoroutineScope.relayWork(query: Query<*>, options: QueryOptions): StateFlow<SessionStatus> {
        val relayPool = pool ?: return MutableStateFlow(SessionStatus(settled = true))
        val fingerprint = QueryFingerprint.create(query.filters, options.relays)
        val cachedFor = options.cachedFor
        if (cachedFor != null) {
            val last = store.lastRefresh(fingerprint)
            if (last != null && nowMillis() - last < cachedFor.inWholeMilliseconds) return MutableStateFlow(SessionStatus(settled = true))
        }
        val oneShot = options.remoteMode as? RemoteMode.OneShot
        val session = RelaySession(
            pool = relayPool,
            scope = this,
            id = "q" + Hex.encode(Crypto.randomBytes(4)),
            oneShot = oneShot != null,
            eoseGrace = config.eoseGrace,
            firstResponseTimeout = config.firstResponseTimeout,
            oneShotTimeout = oneShot?.let { it.timeout ?: config.oneShotTimeout },
            onEvent = { _, event -> if (event.verify()) enqueueIngest(event) },
            onSettled = { answered ->
                flushIngest()
                if (answered && oneShot != null) store.recordRefresh(fingerprint, nowMillis())
            },
        )
        launch {
            try {
                readPlan(query, options, relayPool.liveness).collect { session.reconcile(it.relays, held = it.held) }
            } finally {
                session.close()
            }
        }
        return session.state
    }

    /** A routed read follows the social switch: off, it falls back to the query's own relays. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun readPlan(query: Query<*>, options: QueryOptions, liveness: RelayLiveness): Flow<ReadPlan> {
        val routed = options.useAuthorRelays && (query.outboxAuthors.isNotEmpty() || query.inboxAuthors.isNotEmpty())
        if (!routed) return ownRelaysPlan(query, options, liveness)
        return socialGate.enabled.flatMapLatest { on ->
            if (on) routedPlan(query, options, liveness) else ownRelaysPlan(query, options, liveness)
        }
    }

    private fun ownRelaysPlan(query: Query<*>, options: QueryOptions, liveness: RelayLiveness): Flow<ReadPlan> =
        liveness.unhealthy.map { unhealthy ->
            ReadPlan(RelayRouting.read(query.filters, options.relays, emptyList(), emptyList(), emptyMap(), { it in unhealthy }, config.maxConnections, config.maxRelaysPerUser))
        }.distinctUntilChanged()

    private fun routedPlan(query: Query<*>, options: QueryOptions, liveness: RelayLiveness): Flow<ReadPlan> {
        val pubkeys = (query.outboxAuthors + query.inboxAuthors).distinct()
        requestRelayLists(pubkeys, options.relays)
        val profiles = store.changes(setOf(Table.Profiles))
        val reports = store.changes(setOf(Table.RelayReports))
        // Mailboxes are read from SQLite on every emission: a fetch counts as done only after its commit.
        return combine(profiles, liveness.unhealthy, reports, relayListsInFlight) { _, unhealthy, _, inFlight ->
            val boxes = store.mailboxes(pubkeys)
            val candidates = boxes.values.flatMapTo(LinkedHashSet(options.relays)) { it.outboxes + it.inboxes }
            val standings = if (config.relayMonitors.isEmpty()) emptyMap() else store.relayStandings(candidates)
            if (config.relayMonitors.isNotEmpty()) reportCandidates.update { it + candidates }
            val newest = standings.values.maxOfOrNull { it.lastSeen } ?: 0
            val maxAge = config.relayReportMaxAge.inWholeSeconds
            RelayRouting.read(
                filters = query.filters,
                base = options.relays,
                outboxAuthors = query.outboxAuthors,
                inboxAuthors = query.inboxAuthors,
                mailboxes = boxes,
                skip = { it in unhealthy || standings[it]?.excludes(newest, maxAge) == true },
                maxConnections = config.maxConnections,
                maxRelaysPerUser = config.maxRelaysPerUser,
            ).let { ReadPlan(it, held = pubkeys.any { it in inFlight }) }
        }.distinctUntilChanged()
    }

    /** Fetches kind 10002 for [pubkeys] whose lists are older than `relayListCacheFor`, without waiting. */
    private fun requestRelayLists(pubkeys: List<String>, base: Set<RelayUrl>) {
        val relayPool = pool ?: return
        val now = nowMillis()
        val due = pubkeys.filter { pubkey ->
            val last = store.lastRefresh(relayListKey(pubkey))
            last == null || now - last >= config.relayListCacheFor.inWholeMilliseconds
        }
        var stale = emptyList<String>()
        relayListsInFlight.update { inFlight -> stale = due.filterNot(inFlight::contains); inFlight + stale }
        if (stale.isEmpty()) return
        val relays = config.indexerRelays.ifEmpty { base }.let { all -> relayPool.liveness.filter(all).ifEmpty { all.toList() } }
        val filters = stale.chunked(MAX_AUTHORS_PER_FILTER).map { Filter(authors = it, kinds = listOf(Kinds.RelayList)) }
        oneShot("m", relays.associateWith { filters }, config.relayListTimeout) { answered ->
            if (answered) stale.forEach { store.recordRefresh(relayListKey(it), nowMillis()) }
            relayListsInFlight.update { it - stale.toSet() }
        }
    }

    /** Fetches NIP-66 reports for relays not asked about within half of `relayReportMaxAge`. */
    private fun requestRelayReports(candidates: Set<RelayUrl>) {
        if (config.relayMonitors.isEmpty() || config.monitorRelays.isEmpty() || !socialGate.enabled.value) return
        val now = nowMillis()
        val interval = config.relayReportMaxAge.inWholeMilliseconds / 2
        val due = candidates.filter { relay ->
            val last = reportsRequested[relay]
            (last == null || now - last >= interval).also { if (it) reportsRequested[relay] = now }
        }
        if (due.isEmpty()) return
        // Monitors write the `d` tag with or without the trailing slash. The two spellings go in separate
        // filters: relay.nostr.watch answers nothing when one `#d` list mixes them.
        val filters = due.chunked(MAX_RELAYS_PER_REPORT_FILTER).flatMap { chunk ->
            listOf(chunk.map { it.url + "/" }, chunk.map { it.url }).map { spellings ->
                Filter(authors = config.relayMonitors.toList(), kinds = listOf(Kinds.RelayDiscovery), tags = mapOf("d" to spellings))
            }
        }
        oneShot("r", config.monitorRelays.associateWith { filters }, config.relayListTimeout) {}
    }

    /** A background one-shot fetch whose events land in SQLite like any other. */
    private fun oneShot(prefix: String, plan: Map<RelayUrl, List<Filter>>, timeout: Duration, onSettled: (Boolean) -> Unit) {
        val relayPool = pool ?: return
        RelaySession(
            pool = relayPool,
            scope = scope,
            id = prefix + Hex.encode(Crypto.randomBytes(4)),
            oneShot = true,
            eoseGrace = config.eoseGrace,
            firstResponseTimeout = config.firstResponseTimeout,
            oneShotTimeout = timeout,
            onEvent = { _, event -> if (event.verify()) enqueueIngest(event) },
            onSettled = { answered ->
                flushIngest()
                onSettled(answered)
            },
        ).reconcile(plan)
    }

    private fun enqueueIngest(event: Event) {
        val flushNow = synchronized(pendingIngest) {
            pendingIngest += event
            pendingIngest.size >= config.ingestBatchSize
        }
        if (flushNow) flushIngest()
    }

    private fun flushIngest() {
        val batch = synchronized(pendingIngest) {
            if (pendingIngest.isEmpty()) return
            pendingIngest.toList().also { pendingIngest.clear() }
        }
        runCatching { store.ingest(batch.filter(::admitted), ingestContext) }
    }

    private fun start() {
        // Off the caller's thread: opening the store must not wait on proof expiry.
        scope.launch { store.recomputeProofs(nowMillis() / 1_000) }
        scope.launch { routePublishQueue() }
        if (config.relayMonitors.isNotEmpty()) {
            scope.launch { reportCandidates.debounce(REPORT_REQUEST_DEBOUNCE).collect(::requestRelayReports) }
        }
        scope.launch {
            while (isActive) {
                delay(config.ingestFlushInterval)
                flushIngest()
            }
        }
        scope.launch {
            while (isActive) {
                delay(config.expirationSweepInterval)
                pruneExpired()
            }
        }
        scope.launch {
            while (isActive) {
                val now = nowMillis() / 1_000
                val next = store.nextProofExpiry(now)
                val sweep = config.expirationSweepInterval.inWholeMilliseconds
                val waitMs = if (next == null) sweep else minOf(((next - now) * 1_000L + 50L).coerceAtLeast(0L), sweep)
                delay(waitMs)
                store.recomputeProofs(nowMillis() / 1_000)
            }
        }
    }

    private fun pruneExpired() {
        val now = nowMillis()
        config.pruneRules.forEach { (kind, maxAge) ->
            store.pruneOlderThan(kind, (now - maxAge.inWholeMilliseconds) / 1_000L)
        }
    }

    /**
     * The publish queue as a stream: whenever a row, a relay list, the catalogs, or relay health
     * changes, every pending event goes to destinations it has not been sent to yet. The pool keeps
     * resending unacknowledged events on reconnect; a row is deleted once enough relays accept it.
     */
    private suspend fun routePublishQueue() {
        val relayPool = pool ?: return
        combine(
            store.changes(setOf(Table.PublishQueue, Table.Profiles, Table.Catalogs)),
            relayPool.liveness.unhealthy,
        ) { _, unhealthy -> unhealthy }.collect { unhealthy -> routePending(relayPool, unhealthy) }
    }

    private fun routePending(relayPool: RelayPool, unhealthy: Set<RelayUrl>) {
        val pending = store.pendingPublishes()
        val ids = pending.mapTo(HashSet()) { it.id }
        sentTo.keys.retainAll(ids)
        publishAcks.keys.retainAll(ids)
        if (pending.isEmpty()) return
        val catalogRelays = store.selectedCatalogs().mapNotNull { it.relayUrl }.toSet()
        // Social off: nothing goes to an author's outboxes or a recipient's inboxes, only to the relays asked for.
        val mailboxes = if (socialGate.enabled.value) {
            store.mailboxes(pending.flatMap { listOf(it.pubkey) + RelayRouting.recipients(it) })
        } else {
            emptyMap()
        }
        for (event in pending) {
            val work = Pow.required(event.kind, event.content)
            if (work > 0 && !Pow.meets(event, work)) {
                mine(event, work)
                continue
            }
            val destinations = if (work > 0 && catalogRelays.isNotEmpty()) {
                // Device-private events go only to the catalog relays, per `SPEC.md#device-private-events`.
                catalogRelays
            } else {
                RelayRouting.write(
                    event = event,
                    requested = requestedRelays[event.id].orEmpty(),
                    mailboxes = mailboxes,
                    fallback = writeRelays,
                    skip = { it in unhealthy },
                    maxRelaysPerUser = config.maxRelaysPerUser,
                )
            }
            val sent = sentTo.getOrPut(event.id) { ConcurrentHashMap.newKeySet() }
            val fresh = destinations.filterTo(HashSet()) { sent.add(it) }
            if (fresh.isEmpty()) continue
            relayPool.publish(event, fresh) { relay, accepted, _ -> if (accepted) acknowledge(event.id, relay) }
        }
    }

    private fun acknowledge(eventId: String, relay: RelayUrl) {
        val acks = publishAcks.getOrPut(eventId) { mutableSetOf() }
        synchronized(acks) {
            acks += relay
            if (acks.size < okThreshold(sentTo[eventId]?.size ?: acks.size)) return
        }
        store.dequeuePublish(eventId)
        publishAcks.remove(eventId)
        sentTo.remove(eventId)
        requestedRelays.remove(eventId)
    }

    /**
     * A device-key draft is committed without work so the screen updates at once; the work is added
     * before it leaves the phone. Replacing the row re-runs routing with the mined event. A draft no
     * local key can re-sign stays queued.
     */
    private fun mine(event: Event, work: Int) {
        val signer = deviceSigner?.takeIf { it.publicKey == event.pubkey } ?: return
        if (!mining.add(event.id)) return
        scope.launch(Dispatchers.Default) {
            try {
                val tags = Pow.mine(event.pubkey, event.createdAt, event.kind, event.tags, event.content, work)
                val mined = signer.sign(event.createdAt, event.kind, tags, event.content)
                requestedRelays[event.id]?.let { requestedRelays[mined.id] = it }
                store.replaceQueuedPublish(event.id, mined, ingestContext)
                requestedRelays.remove(event.id)
            } finally {
                mining.remove(event.id)
            }
        }
    }

    /** Where a read goes; [held] while the relay lists that could widen it are still being fetched. */
    private data class ReadPlan(val relays: Map<RelayUrl, List<Filter>>, val held: Boolean = false)

    companion object {
        private val APP_TABLES = setOf(Table.Apps, Table.Proofs, Table.Catalogs)
        private const val MAX_AUTHORS_PER_FILTER = 500
        private const val MAX_RELAYS_PER_REPORT_FILTER = 100
        private val REPORT_REQUEST_DEBOUNCE = 1.seconds

        private fun relayListKey(pubkey: String) = "nip65:$pubkey"
        private val openDatabases = mutableSetOf<String>()

        private fun downloadsDir(databasePath: String) = File(File(databasePath).parentFile, "downloads")

        fun create(
            context: Context,
            parentScope: CoroutineScope,
            config: IoliteConfig = IoliteConfig(),
            http: HttpTransport? = null,
            webSocket: WebSocketFactory? = null,
            signer: Signer? = null,
            deviceSigner: LocalSigner? = signer as? LocalSigner,
            writeRelays: Set<RelayUrl> = emptySet(),
            device: DeviceProfile = DeviceProfile(abis = listOf("arm64-v8a"), sdk = 29),
        ): Iolite = open(
            databasePath = context.applicationContext.getDatabasePath(config.databaseName).canonicalPath,
            parentScope = parentScope,
            config = config,
            device = device,
            http = http,
            webSocket = webSocket,
            signer = signer,
            deviceSigner = deviceSigner,
            writeRelays = writeRelays,
            nowMillis = { System.currentTimeMillis() },
            openConnection = ::openBundled,
        )

        fun createForTesting(
            databasePath: String,
            parentScope: CoroutineScope,
            config: IoliteConfig = IoliteConfig(),
            device: DeviceProfile = DeviceProfile(abis = listOf("arm64-v8a"), sdk = 34),
            http: HttpTransport? = null,
            webSocket: WebSocketFactory? = null,
            signer: Signer? = null,
            deviceSigner: LocalSigner? = signer as? LocalSigner,
            writeRelays: Set<RelayUrl> = emptySet(),
            nowMillis: () -> Long = { System.currentTimeMillis() },
        ): Iolite = open(
            databasePath, parentScope, config, device, http, webSocket, signer, deviceSigner, writeRelays, nowMillis,
            ::openBundled,
        )

        internal fun createForTesting(
            databasePath: String,
            parentScope: CoroutineScope,
            config: IoliteConfig = IoliteConfig(),
            device: DeviceProfile = DeviceProfile(abis = listOf("arm64-v8a"), sdk = 34),
            http: HttpTransport? = null,
            webSocket: WebSocketFactory? = null,
            signer: Signer? = null,
            deviceSigner: LocalSigner? = signer as? LocalSigner,
            writeRelays: Set<RelayUrl> = emptySet(),
            nowMillis: () -> Long = { System.currentTimeMillis() },
            openConnection: (String) -> SQLiteConnection,
        ): Iolite = open(
            databasePath, parentScope, config, device, http, webSocket, signer, deviceSigner, writeRelays, nowMillis,
            openConnection,
        )

        private fun open(
            databasePath: String,
            parentScope: CoroutineScope,
            config: IoliteConfig,
            device: DeviceProfile,
            http: HttpTransport?,
            webSocket: WebSocketFactory?,
            signer: Signer?,
            deviceSigner: LocalSigner?,
            writeRelays: Set<RelayUrl>,
            nowMillis: () -> Long,
            openConnection: (String) -> SQLiteConnection,
        ): Iolite {
            config.validate()
            val parentJob = requireNotNull(parentScope.coroutineContext[Job]) { "parentScope must contain an active Job" }
            require(parentJob.isActive) { "parentScope must be active" }
            synchronized(openDatabases) {
                check(databasePath !in openDatabases) { "An Iolite instance already owns this database" }
                openDatabases += databasePath
            }
            try {
                val job = SupervisorJob(parentJob)
                val scope = CoroutineScope(parentScope.coroutineContext + job + Dispatchers.IO)
                val nowSeconds = { nowMillis() / 1_000 }
                val store = IoliteStore(databasePath, openConnection = openConnection, log = config.log)
                // Only this instance downloads here, so whatever is left came from a process that died mid-sync.
                downloadsDir(databasePath).deleteRecursively()
                val importer = CatalogImporter(store, File(File(databasePath).parentFile, "icons"), config, device, nowSeconds)
                return Iolite(
                    store = store,
                    importer = importer,
                    scope = scope,
                    job = job,
                    databasePath = databasePath,
                    http = http,
                    pool = webSocket?.let {
                        RelayPool(it, scope, signer, nowSeconds, RelayLiveness(config.liveness, scope, nowMillis))
                    },
                    config = config,
                    device = device,
                    deviceSigner = deviceSigner,
                    writeRelays = writeRelays,
                    nowMillis = nowMillis,
                ).also { it.start() }
            } catch (failure: Throwable) {
                synchronized(openDatabases) { openDatabases.remove(databasePath) }
                throw failure
            }
        }
    }
}
