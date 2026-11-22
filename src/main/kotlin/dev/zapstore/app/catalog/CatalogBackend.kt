package dev.zapstore.app.catalog

import dev.zapstore.iolite.AppFilter
import dev.zapstore.iolite.AppRecord
import dev.zapstore.iolite.CatalogBundle
import dev.zapstore.iolite.CatalogImportResult
import dev.zapstore.iolite.CatalogProgress
import dev.zapstore.iolite.CatalogRecord
import dev.zapstore.iolite.CatalogSyncResult
import dev.zapstore.iolite.Iolite
import dev.zapstore.iolite.RelayUrl
import kotlinx.coroutines.flow.Flow

/** What [CatalogSync] uses of the catalog database and its relays, so a sync can be tested without either. */
interface CatalogBackend {
    fun observeApps(filter: AppFilter): Flow<List<AppRecord>>

    fun bundleSigner(bundle: CatalogBundle): String?

    fun catalogs(): List<CatalogRecord>

    fun allCatalogs(): List<CatalogRecord>

    fun appCount(): Int

    fun needsDefaultCatalog(): Boolean

    fun seedDefaultCatalog(pubkey: String, endpoint: RelayUrl): CatalogRecord?

    fun importBundledSnapshot(
        catalogId: Long,
        bundled: CatalogBundle,
        endpoint: RelayUrl,
        progress: CatalogProgress,
    ): CatalogImportResult?

    /** See [Iolite.syncCatalog]. */
    fun syncCatalog(
        catalogId: Long,
        useOnion: Boolean,
        endpoint: RelayUrl?,
        client: String,
        active: String,
        onResponse: () -> Unit,
        progress: CatalogProgress,
    ): CatalogSyncResult

    suspend fun ensureCatalogRelays(catalog: CatalogRecord): CatalogRecord

    suspend fun addCatalog(pubkey: String, hints: Set<RelayUrl>, client: String, useOnion: Boolean): CatalogRecord

    suspend fun removeCatalog(id: Long): Boolean

    fun wipeLocalData()
}

class IoliteCatalogBackend(private val iolite: Iolite) : CatalogBackend {
    override fun observeApps(filter: AppFilter) = iolite.observeApps(filter)

    override fun bundleSigner(bundle: CatalogBundle) = iolite.bundleSigner(bundle)

    override fun catalogs() = iolite.catalogs()

    override fun allCatalogs() = iolite.allCatalogs()

    override fun appCount() = iolite.appCount()

    override fun needsDefaultCatalog() = iolite.needsDefaultCatalog()

    override fun seedDefaultCatalog(pubkey: String, endpoint: RelayUrl) = iolite.seedDefaultCatalog(pubkey, endpoint)

    override fun importBundledSnapshot(
        catalogId: Long,
        bundled: CatalogBundle,
        endpoint: RelayUrl,
        progress: CatalogProgress,
    ) = iolite.importBundledSnapshot(catalogId, bundled, endpoint, progress)

    override fun syncCatalog(
        catalogId: Long,
        useOnion: Boolean,
        endpoint: RelayUrl?,
        client: String,
        active: String,
        onResponse: () -> Unit,
        progress: CatalogProgress,
    ) = iolite.syncCatalog(
        catalogId = catalogId,
        useOnion = useOnion,
        endpoint = endpoint,
        client = client,
        active = active,
        onResponse = onResponse,
        progress = progress,
    )

    override suspend fun ensureCatalogRelays(catalog: CatalogRecord) = iolite.ensureCatalogRelays(catalog)

    override suspend fun addCatalog(pubkey: String, hints: Set<RelayUrl>, client: String, useOnion: Boolean) =
        iolite.addCatalog(pubkey, hints, client, useOnion)

    override suspend fun removeCatalog(id: Long) = iolite.removeCatalog(id)

    override fun wipeLocalData() = iolite.wipeLocalData()
}
