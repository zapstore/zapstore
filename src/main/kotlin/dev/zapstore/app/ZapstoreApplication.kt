package dev.zapstore.app

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.crossfade
import dev.zapstore.app.components.ZapMotion
import dev.zapstore.app.components.animationsEnabled
import coil3.annotation.ExperimentalCoilApi
import coil3.network.ConnectivityChecker
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dev.zapstore.app.account.AccountStore
import dev.zapstore.app.account.Nip55Bridge
import dev.zapstore.app.catalog.CatalogGate
import dev.zapstore.app.catalog.CatalogSync
import dev.zapstore.app.catalog.IoliteCatalogBackend
import dev.zapstore.app.catalog.CatalogSyncWorker
import dev.zapstore.app.catalog.AwayUpdates
import dev.zapstore.app.catalog.ActiveDays
import dev.zapstore.app.catalog.PrefsActiveMark
import dev.zapstore.app.catalog.PrefsCatchUpMark
import dev.zapstore.app.catalog.PrefsSeenMark
import dev.zapstore.app.catalog.catalogGateFlow
import dev.zapstore.app.install.BackgroundUpdateWorker
import dev.zapstore.app.install.Installer
import dev.zapstore.app.catalog.installedApps
import dev.zapstore.app.search.QueryEncoder
import dev.zapstore.app.transport.NetworkMode
import dev.zapstore.app.transport.NetworkRuntime
import dev.zapstore.iolite.AppFilter
import dev.zapstore.iolite.CatalogBundle
import dev.zapstore.iolite.DeviceProfile
import dev.zapstore.iolite.Iolite
import dev.zapstore.iolite.IoliteConfig
import dev.zapstore.iolite.LocalSigner
import dev.zapstore.iolite.Query
import dev.zapstore.iolite.QueryOptions
import dev.zapstore.iolite.RemoteMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Process-wide singletons: network, the Iolite client, and catalog sync. Screens get these from here. */
class ZapstoreApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var secrets: SecretStore
        private set
    lateinit var deviceSigner: LocalSigner
        private set
    lateinit var settings: DeviceSettings
        private set
    lateinit var account: AccountStore
        private set
    lateinit var network: NetworkRuntime
        private set
    lateinit var iolite: Iolite
        private set
    lateinit var queryEncoder: QueryEncoder
        private set
    lateinit var catalogSync: CatalogSync
        private set

    /** Whether there is app data to show; the app opens only when there is. */
    lateinit var catalogGate: StateFlow<CatalogGate>
        private set
    lateinit var lists: DeviceLists
        private set
    lateinit var keyBackup: DeviceKeyBackup
        private set
    lateinit var wallet: Wallet
        private set
    lateinit var onboarding: Onboarding
        private set
    lateinit var bugReports: BugReports
        private set
    lateinit var installer: Installer
        private set
    lateinit var awayUpdates: AwayUpdates
        private set
    private var reportsSent = false
    private var foregroundSync: Job? = null

    /** This install carried a device key over from the Flutter app. */
    var migratedFromFlutter = false
        private set

    /** This phone had the Flutter app, whether or not its key came over. */
    var upgradedFromFlutter = false
        private set

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        secrets = SecretStore(this)
        val carriedFlutterKey = FlutterMigration.run(this, secrets)
        migratedFromFlutter = carriedFlutterKey
        upgradedFromFlutter = FlutterMigration.found(this)
        onboarding = Onboarding(this)
        deviceSigner = DeviceKeys.loadOrCreate(secrets)
        account = AccountStore(this, secrets, Nip55Bridge(this))
        wallet = Wallet(secrets)
        scope.launch(Dispatchers.IO) {
            FlutterMigration.cleanUp(this@ZapstoreApplication)
        }
        settings = DeviceSettings(this, scope, NetworkMode.DirectOnly)
        network = NetworkRuntime(this, scope, settings.state.value.networkMode)
        AppLog.i(
            "start",
            "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) android ${Build.VERSION.RELEASE} sdk ${Build.VERSION.SDK_INT} " +
                "abi ${Build.SUPPORTED_ABIS.firstOrNull()} network ${settings.state.value.networkMode}" +
                if (upgradedFromFlutter) " upgraded from Flutter" else "",
        )
        queryEncoder = QueryEncoder(this)
        registerComponentCallbacks(queryEncoder)
        scope.launch(Dispatchers.IO) { runCatching { queryEncoder.prepare() } }
        scope.launch { Emoji.replace(":zap:") }
        iolite = Iolite.create(
            context = this,
            parentScope = scope,
            config = IoliteConfig(
                databaseName = "zapstore.db",
                indexerRelays = AppConfig.indexerRelays,
                relayMonitors = AppConfig.relayMonitors,
                monitorRelays = AppConfig.monitorRelays,
                social = settings.state.value.social,
                log = { message, error -> if (error == null) AppLog.i("iolite", message) else AppLog.w("iolite", message, error) },
            ),
            http = network.http,
            webSocket = network.webSocket,
            signer = deviceSigner,
            deviceSigner = deviceSigner,
            writeRelays = AppConfig.writeRelays,
            device = DeviceProfile(abis = AppConfig.supportedAbis, sdk = Build.VERSION.SDK_INT),
        )
        lists = DeviceLists(iolite, scope)
        bugReports = BugReports(
            this,
            iolite,
            recipient = { if (::catalogSync.isInitialized) catalogSync.defaultCatalogKey() else null },
            enabled = { settings.state.value.bugReports },
        )
        AppLog.onError = bugReports::record
        keyBackup = DeviceKeyBackup(this, secrets, iolite, account)
        catalogSync = CatalogSync(
            IoliteCatalogBackend(iolite),
            scope,
            ignored = lists.ignoredLoaded,
            readInstalledApps = ::installedApps,
            bundledSnapshot = CatalogBundle { assets.open(BUNDLED_CATALOG_DELTA) }
                .takeIf { runCatching { assets.open(BUNDLED_CATALOG_DELTA).close() }.isSuccess },
            useOnion = { network.mode.value.usesTor },
            awaitRemote = { network.awaitRemoteReady(TOR_WAIT_MS) },
            pinnedKey = AppConfig.catalogPubkey,
            // Nothing leaves the phone until the user has chosen Direct or Tor on the first welcome slide and continued.
            remoteAllowed = { onboarding.done || OnboardingStep.Privacy in onboarding.completed() },
            abortTransfers = { network.abortTransfers() },
            catchUpMark = PrefsCatchUpMark(this),
            activeDays = ActiveDays(PrefsActiveMark(this)),
            countsUsage = { settings.state.value.usageCount },
        )
        catalogGate = catalogGateFlow(iolite, catalogSync, scope)
        // No sync here: a process WorkManager starts runs its own, and coming to the foreground starts one.
        installer = Installer(this, scope, { network.transport.callFactory }, iolite::proof)
        awayUpdates = AwayUpdates(PrefsSeenMark(this))
        scope.launch {
            // Prune reads only the listings of apps with a task; the whole catalog is tens of MB.
            val taskListings = installer.tasks.map { it.keys }.distinctUntilChanged()
                .flatMapLatest { ids -> iolite.observeApps(AppFilter(appIds = ids)) }
            combine(taskListings, catalogSync.installedApps, ::Pair)
                .debounce(1_000)
                .collect { (apps, installed) -> installer.prune(apps, installed) }
        }
        watchPackages()
        settings.attach(iolite)
        scope.launch {
            SocialSwitch(
                social = settings.state.map { it.social },
                setReads = iolite::setSocial,
                signOut = account::signOut,
                wipe = { withContext(Dispatchers.IO) { iolite.wipeSocial(AppConfig.catalogStackAuthors(iolite.allCatalogs())) } },
            ).run()
        }
        scope.launch {
            settings.state.map { it.networkMode }.distinctUntilChanged().collect { mode ->
                val changed = mode != network.mode.value
                network.setMode(mode)
                // A catalog download already under way used the old mode; it must not finish there.
                if (changed) catalogSync.restartIfRunning()
            }
        }
        network.onConnectionsReset {
            iolite.refreshConnections()
            SingletonImageLoader.get(this).memoryCache?.clear()
        }

        SingletonImageLoader.setSafe { context ->
            @OptIn(ExperimentalCoilApi::class)
            ImageLoader.Builder(context)
                .crossfade(if (context.animationsEnabled()) ZapMotion.BASE else 0)
                .components {
                    add(
                        OkHttpNetworkFetcherFactory(
                            callFactory = { network.callFactory },
                            connectivityChecker = { ConnectivityChecker.ONLINE },
                        ),
                    )
                }
                .build()
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                awayUpdates.enteredForeground()
                network.setForeground(true)
                iolite.setRelayTrafficEnabled(true)
                catalogSync.request(opened = true)
                foregroundSync?.cancel()
                foregroundSync = scope.launch { syncWhileOpen() }
                if (!reportsSent) {
                    reportsSent = true
                    scope.launch(Dispatchers.IO) { bugReports.sendPending() }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                awayUpdates.leftForeground()
                foregroundSync?.cancel()
                iolite.setRelayTrafficEnabled(false)
                releaseNetwork()
            }
        })
        scope.launch {
            // A download that outlived the screen was holding Tor up; let go when the last one ends.
            installer.tasks.map { tasks -> tasks.values.any { it.transferring } }
                .distinctUntilChanged()
                .drop(1)
                .filter { !it }
                .collect { releaseNetwork() }
        }
        scope.launch {
            settings.state.map { it.syncInterval }.distinctUntilChanged().collect { interval ->
                CatalogSyncWorker.schedule(this@ZapstoreApplication, interval)
            }
        }
        scope.launch {
            settings.state
                .distinctUntilChanged { a, b ->
                    a.backgroundUpdateInterval == b.backgroundUpdateInterval &&
                        a.backgroundAutoUpdatesAnyNetwork == b.backgroundAutoUpdatesAnyNetwork
                }
                .collect { BackgroundUpdateWorker.apply(this@ZapstoreApplication, it) }
        }
        if (DeviceKeys.takeRestorePending(this) || FlutterMigration.takeFetchPending(this)) restoreDevicePrivate()
    }

    /**
     * Tor sleeps when nothing needs it: Zapstore is off screen and no download is running. Dropping
     * its connections under a running download would end it as soon as the user left the screen.
     */
    fun releaseNetwork() {
        scope.launch(Dispatchers.Main) {
            val onScreen = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (!onScreen && !installer.transferring) network.setForeground(false)
        }
    }

    /** Installs, updates and removals from any source reach My apps and the app page without polling. */
    private fun watchPackages() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = catalogSync.refreshInstalled()
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(receiver, filter)
    }

    /** While Zapstore is in the foreground the catalog syncs on its own timer; the setting is for background syncs. */
    private suspend fun syncWhileOpen() {
        while (true) {
            delay(FOREGROUND_SYNC_MS)
            catalogSync.request(force = true)
        }
    }

    /**
     * Fetches a restored key's device state and lists once, per `iolite/SPEC.md#device-private-events`.
     * Only the catalog relay: a one-shot ends after the first EOSE, and the write relays do not store these events.
     */
    private fun restoreDevicePrivate() {
        scope.launch {
            runCatching {
                iolite.query(
                    Query.devicePrivate(deviceSigner.publicKey),
                    QueryOptions.remote(relays = setOf(AppConfig.catalogRelay), remoteMode = RemoteMode.OneShot()),
                ).first { it.settled }
            }.onFailure { AppLog.w("start", "device lists fetch failed", it) }
        }
    }

    private companion object {
        const val BUNDLED_CATALOG_DELTA = "bundle-0-1.tar.zst"
        const val TOR_WAIT_MS = 90_000L
        const val FOREGROUND_SYNC_MS = 5 * 60_000L
    }
}
