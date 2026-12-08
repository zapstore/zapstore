package dev.zapstore.iolite

import org.json.JSONObject
import androidx.sqlite.execSQL
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IoliteContractsTest {
    @Test
    fun catalogListNamesCatalogsByKeyAndNeverFetches() = runBlocking {
        val signer = LocalSigner(SECRET)
        val http = HttpTransport { _, _ -> error("catalog list must not fetch") }
        withIolite(http = http, signer = signer) { iolite ->
            val content = signer.encryptToSelf(JSONArray().put(JSONArray(listOf("p", KEY_C))).toString())
            val event = signer.sign(
                1_700_000_100,
                Kinds.CatalogRelayList,
                listOf(listOf("p", KEY_A, "wss://relay.example.com"), listOf("p", KEY_B)),
                content,
            )
            iolite.ingest(listOf(event))
            val selected = iolite.catalogs()
            assertEquals(listOf(KEY_A, KEY_B, KEY_C), selected.map { it.manifestPubkey })
            assertEquals(listOf(false, false, true), selected.map { it.isPrivate })
            assertEquals(listOf(0, 1, 2), selected.map { it.position })
            assertEquals(listOf("wss://relay.example.com"), selected.first().hints.map { it.url })
            assertTrue(selected.all { it.relays.isEmpty() && it.relayUrl == null })
            delay(80)
            assertEquals(3, iolite.allCatalogs().size)
        }
    }

    @Test
    fun socialStacksListPublicStacksOnly() = runBlocking {
        val device = LocalSigner(SECRET)
        val other = LocalSigner(Hex.decode("0000000000000000000000000000000000000000000000000000000000000002"))
        withIolite(signer = device) { iolite ->
            suspend fun stack(signer: LocalSigner, d: String, at: Long, public: Boolean) = signer.sign(
                at,
                Kinds.AppStack,
                listOfNotNull(
                    listOf("d", d),
                    listOf("name", d),
                    if (public) listOf("a", "32267:${signer.publicKey}:com.example.$d") else null,
                ),
                if (public) "" else signer.encryptToSelf("[]"),
            )
            iolite.ingest(
                listOf(
                    stack(other, "older", 1_700_000_100, public = true),
                    stack(other, "newer", 1_700_000_200, public = true),
                    stack(other, "secret", 1_700_000_300, public = false),
                    stack(device, "mine", 1_700_000_400, public = true),
                ),
            )
            val query = Query.socialStacks(listOf("android-arm64-v8a"), limit = 10)
            val names = iolite.query(query, QueryOptions.local()).first().items.map { it.identifier }
            assertEquals(listOf("newer", "older"), names)
            val older = Query.socialStacks(listOf("android-arm64-v8a"), limit = 10, until = 1_700_000_150)
            assertEquals(listOf("older"), iolite.query(older, QueryOptions.local()).first().items.map { it.identifier })
        }
    }

    @Test
    fun rehydrateCatalogPreferencesAndStack() = runBlocking {
        val signer = LocalSigner(SECRET)
        withIolite(signer = signer) { iolite ->
            val list = signer.sign(
                1_700_000_100,
                Kinds.CatalogRelayList,
                listOf(listOf("p", KEY_A, "wss://relay.zapstore.dev")),
                signer.encryptToSelf(JSONArray().put(JSONArray(listOf("p", KEY_B))).toString()),
            )
            iolite.ingest(listOf(list))
            iolite.ingest(
                listOf(signer.sign(
                    1_700_000_101,
                    Kinds.Preferences,
                    listOf(listOf("d", "ui"), listOf("client", "zapstore")),
                    """{"theme":"dark"}""",
                )),
            )
            iolite.ingest(
                listOf(signer.sign(
                    1_700_000_102,
                    Kinds.AppStack,
                    listOf(
                        listOf("d", "privacy"),
                        listOf("name", "Privacy"),
                        listOf("a", "32267:${signer.publicKey}:com.example.app"),
                        listOf("client", "zapstore"),
                    ),
                    signer.encryptToSelf(JSONArray().put("32267:${signer.publicKey}:com.hidden").toString()),
                )),
            )

            val restoredList = iolite.rehydrateCatalogRelayList()
            assertTrue(restoredList.id != list.id)
            assertEquals(listOf(listOf("p", KEY_A, "wss://relay.zapstore.dev")), restoredList.tags)
            assertEquals(
                listOf(listOf("p", KEY_B)),
                JSONArray(signer.decryptFromSelf(restoredList.content)).toStringLists(),
            )

            val restoredPrefs = iolite.rehydratePreferences("ui", signer)
            assertEquals("ui", restoredPrefs.dTag())
            assertEquals("""{"theme":"dark"}""", restoredPrefs.content)
            assertEquals("zapstore", restoredPrefs.tagValue("client"))

            val restoredStack = iolite.rehydrateStack("privacy", signer)
            assertEquals("privacy", restoredStack.dTag())
            assertEquals("Privacy", restoredStack.tagValue("name"))
            assertEquals("android-arm64-v8a", restoredStack.tagValue("f"))
            assertEquals("zapstore", restoredStack.tagValue("client"))
            assertEquals(
                listOf("32267:${signer.publicKey}:com.hidden"),
                JSONArray(signer.decryptFromSelf(restoredStack.content)).let { array ->
                    List(array.length()) { array.getString(it) }
                },
            )
        }
    }

    @Test
    fun setStackReplacesAppsAndKeepsWhatItDoesNotModel() = runBlocking {
        val user = LocalSigner(ByteArray(32) { 7 })
        withIolite(signer = LocalSigner(SECRET)) { iolite ->
            val created = iolite.setStack(user, "music", "Music", listOf(AppCoordinate("aa", "org.one")))
            assertEquals(listOf("32267:aa:org.one"), created.tagValues("a"))
            assertEquals("", created.content)
            iolite.ingest(
                listOf(user.sign(
                    created.createdAt + 1,
                    Kinds.AppStack,
                    created.tags + listOf(listOf("description", "Good sound"), listOf("client", "zapstore")),
                    "",
                )),
            )
            val edited = iolite.setStack(
                user,
                "music",
                "Music",
                listOf(AppCoordinate("aa", "org.one"), AppCoordinate("bb", "org.two"), AppCoordinate("bb", "org.two")),
            )
            assertEquals(listOf("32267:aa:org.one", "32267:bb:org.two"), edited.tagValues("a"))
            assertEquals("Good sound", edited.tagValue("description"))
            assertEquals("zapstore", edited.tagValue("client"))
        }
    }

    @Test
    fun setStackWritesUpdatesAndClearsDescription() = runBlocking {
        val user = LocalSigner(ByteArray(32) { 8 })
        withIolite(signer = LocalSigner(SECRET)) { iolite ->
            val apps = listOf(AppCoordinate("aa", "org.one"))
            val created = iolite.setStack(user, "privacy", "Privacy", apps, description = "  Tools I trust  ")
            assertEquals("Tools I trust", created.tagValue("description"))

            val updated = iolite.setStack(user, "privacy", "Privacy", apps, description = "Updated summary")
            assertEquals("Updated summary", updated.tagValue("description"))

            val cleared = iolite.setStack(user, "privacy", "Privacy", apps, description = "   ")
            assertNull(cleared.tagValue("description"))
        }
    }

    @Test
    fun catalogManifestsAreNotStoredAsPreferences() = runBlocking {
        val signer = LocalSigner(SECRET)
        withIolite(signer = signer) { iolite ->
            val manifest = signer.sign(
                1_700_000_100,
                Kinds.Preferences,
                listOf(listOf("d", "catalog"), listOf("from", "0"), listOf("to", "1"), listOf("v", "1")),
                "{}",
            )
            assertEquals(0, iolite.ingest(listOf(manifest)))
            assertTrue(runCatching { iolite.rehydratePreferences("catalog", signer) }.isFailure)
        }
    }

    @Test
    fun pruneRemovesOldZaps() = runBlocking {
        val signer = LocalSigner(SECRET)
        withIolite(
            signer = signer,
            config = IoliteConfig(
                expirationSweepInterval = 20.milliseconds,
                pruneRules = mapOf(Kinds.Zap to 1.seconds),
            ),
            nowMillis = { 10_000L },
        ) { iolite ->
            iolite.ingest(
                listOf(signer.sign(
                    1,
                    Kinds.Zap,
                    listOf(listOf("i", "com.example.app"), listOf("amount", "1000000")),
                    "",
                )),
            )
            val newZap = signer.sign(
                10,
                Kinds.Zap,
                listOf(listOf("i", "com.example.app"), listOf("amount", "2000000")),
                "",
            )
            iolite.ingest(listOf(newZap))
            delay(80)
            val zaps = iolite.query(Query.zaps(listOf(AppCoordinate(signer.publicKey, "com.example.app")))).first { true }
            assertTrue(zaps.settled)
            assertTrue(zaps.relays.isEmpty())
            assertEquals(listOf(newZap.id), zaps.items.map { it.eventId })
            assertEquals(2_000L, zaps.items.single().amountSats)
        }
    }

    @Test
    fun zapsNameTheSenderOfTheZapRequest() = runBlocking {
        val wallet = LocalSigner(SECRET)
        val sender = "ab".repeat(32)
        withIolite(signer = wallet) { iolite ->
            val request = JSONObject().put("kind", 9734).put("pubkey", sender).toString()
            iolite.ingest(
                listOf(wallet.sign(
                    1_700_000_000,
                    Kinds.Zap,
                    listOf(listOf("i", "com.example.app"), listOf("amount", "21000"), listOf("description", request)),
                    "",
                )),
            )
            val zaps = iolite.query(Query.zaps(listOf(AppCoordinate(wallet.publicKey, "com.example.app")))).first { it.items.isNotEmpty() }
            assertEquals(sender, zaps.items.single().pubkey)
        }
    }

    @Test
    fun aReceiptWithoutATagIsForTheAppItsZapRequestNames() = runBlocking {
        val wallet = LocalSigner(SECRET)
        val sender = "ab".repeat(32)
        val coordinate = AppCoordinate("cd".repeat(32), "com.example.app")
        withIolite(signer = wallet) { iolite ->
            val request = JSONObject()
                .put("kind", 9734)
                .put("pubkey", sender)
                .put("content", "thanks for the app")
                .put("tags", JSONArray().put(JSONArray().put("a").put(coordinate.toString())))
                .toString()
            val receipt = wallet.sign(
                1_700_000_000,
                Kinds.Zap,
                listOf(listOf("p", "ee".repeat(32)), listOf("amount", "21000"), listOf("description", request)),
                "",
            )
            val stranger = wallet.sign(1_700_000_001, Kinds.Zap, listOf(listOf("amount", "21000")), "")
            iolite.ingest(listOf(receipt, stranger))
            val zaps = iolite.query(Query.zaps(listOf(coordinate))).first { it.items.isNotEmpty() }
            assertEquals(listOf(receipt.id), zaps.items.map { it.eventId })
            assertEquals(sender, zaps.items.single().pubkey)
            assertEquals("thanks for the app", zaps.items.single().note)
        }
    }

    @Test
    fun zapsAreReadByTheAppsCoordinatesAndByWhoTheyArePaidTo() {
        val coordinate = AppCoordinate("cd".repeat(32), "com.example.app")
        val catalog = "cd".repeat(32)
        val owner = "ef".repeat(32)
        val query = Query.zaps(listOf(coordinate), recipients = listOf(catalog, owner, catalog), lists = listOf(catalog, owner), limit = 500)
        assertEquals(
            listOf(
                Filter(kinds = listOf(Kinds.Zap), tags = mapOf("a" to listOf(coordinate.toString())), limit = 500),
                Filter(kinds = listOf(Kinds.Zap), tags = mapOf("p" to listOf(catalog, owner)), limit = Query.RECEIPT_LIMIT),
            ),
            query.filters,
        )
        assertEquals(listOf(catalog, owner), query.inboxAuthors)
        assertEquals(1, Query.zaps(listOf(coordinate)).filters.size)
    }

    @Test
    fun commentsAreReadFromTheInboxesOfTheNamedLists() {
        val coordinate = AppCoordinate("cd".repeat(32), "com.example.app")
        val owner = "ef".repeat(32)
        assertEquals(listOf(coordinate.pubkey), Query.comments(listOf(coordinate)).inboxAuthors)
        assertEquals(listOf(coordinate.pubkey, owner), Query.comments(listOf(coordinate), lists = listOf(coordinate.pubkey, owner)).inboxAuthors)
    }

    @Test
    fun commentsAreIndexedFromAddressTag() = runBlocking {
        val signer = LocalSigner(SECRET)
        withIolite(signer = signer) { iolite ->
            val coordinate = AppCoordinate(signer.publicKey, "com.example.app")
            val event = signer.sign(
                1_700_000_000,
                Kinds.Comment,
                listOf(listOf("A", coordinate.toString())),
                "great app",
            )
            iolite.ingest(listOf(event))
            val comments = iolite.query(Query.comments(listOf(coordinate))).first { it.items.isNotEmpty() }
            assertEquals(listOf(event.id), comments.items.map { it.eventId })
            assertEquals(listOf("great app"), comments.items.map { it.content })
            assertEquals(listOf("com.example.app"), comments.items.map { it.appId })
        }
    }

    @Test
    fun commentsIndexParentEventTag() = runBlocking {
        val signer = LocalSigner(SECRET)
        withIolite(signer = signer) { iolite ->
            val coordinate = AppCoordinate(signer.publicKey, "com.example.app")
            val root = signer.sign(
                1_700_000_000,
                Kinds.Comment,
                listOf(listOf("A", coordinate.toString())),
                "root",
            )
            val reply = signer.sign(
                1_700_000_100,
                Kinds.Comment,
                listOf(listOf("A", coordinate.toString()), listOf("e", root.id)),
                "reply",
            )
            iolite.ingest(listOf(root, reply))
            val comments = iolite.query(Query.comments(listOf(coordinate))).first { it.items.size == 2 }
            assertEquals(root.id, comments.items.single { it.eventId == reply.id }.parentEventId)
            assertNull(comments.items.single { it.eventId == root.id }.parentEventId)
        }
    }

    @Test
    fun commentsAreReadByCoordinateAndByAppIdInOneRequest() {
        val coordinate = AppCoordinate("cd".repeat(32), "com.example.app")
        val owner = AppCoordinate("ef".repeat(32), "com.example.app")
        val query = Query.comments(listOf(coordinate, owner), limit = 50)
        assertEquals(
            listOf(
                Filter(kinds = listOf(Kinds.Comment), tags = mapOf("A" to listOf(coordinate.toString(), owner.toString())), limit = 50),
                Filter(kinds = listOf(Kinds.Comment), tags = mapOf("i" to listOf("com.example.app")), limit = 50),
            ),
            query.filters,
        )
    }

    @Test
    fun aCommentOnAnotherCoordinateIsStoredWithItsRootSoTheListsCanBeToldApart() = runBlocking {
        val signer = LocalSigner(SECRET)
        withIolite(signer = signer) { iolite ->
            val ours = AppCoordinate(signer.publicKey, "com.example.app")
            val theirs = AppCoordinate("ab".repeat(32), "com.example.app")
            val main = signer.sign(1_700_000_000, Kinds.Comment, listOf(listOf("A", ours.toString()), listOf("i", "com.example.app")), "on ours")
            val other = signer.sign(1_700_000_100, Kinds.Comment, listOf(listOf("A", theirs.toString()), listOf("i", "com.example.app")), "on theirs")
            iolite.ingest(listOf(main, other))
            val comments = iolite.query(Query.comments(listOf(ours))).first { it.items.size == 2 }
            assertEquals(ours.toString(), comments.items.single { it.eventId == main.id }.root)
            assertEquals(theirs.pubkey, comments.items.single { it.eventId == other.id }.rootPubkey)
        }
    }

    @Test
    fun stackCommentsAreReadByTheStacksCoordinateAndHaveNoApp() = runBlocking {
        val signer = LocalSigner(SECRET)
        withIolite(signer = signer) { iolite ->
            val root = "${Kinds.AppStack}:${"ab".repeat(32)}:privacy"
            val query = Query.stackComments(root, lists = listOf("ab".repeat(32), "cd".repeat(32), "ab".repeat(32)), limit = 20)
            assertEquals(listOf(Filter(kinds = listOf(Kinds.Comment), tags = mapOf("A" to listOf(root)), limit = 20)), query.filters)
            assertEquals(listOf("ab".repeat(32), "cd".repeat(32)), query.inboxAuthors)
            val on = signer.sign(1_700_000_000, Kinds.Comment, listOf(listOf("A", root), listOf("K", Kinds.AppStack.toString())), "nice stack")
            val elsewhere = signer.sign(1_700_000_100, Kinds.Comment, listOf(listOf("A", "${Kinds.AppStack}:${"ab".repeat(32)}:games")), "other stack")
            iolite.ingest(listOf(on, elsewhere))
            val comments = iolite.query(query).first { it.items.isNotEmpty() }
            assertEquals(listOf(on.id), comments.items.map { it.eventId })
            assertNull(comments.items.single().appId)
        }
    }

    @Test
    fun aPersonsActivityIsTheirCommentsAndTheZapsTheySent() = runBlocking {
        val signer = LocalSigner(SECRET)
        val wallet = LocalSigner(ByteArray(32) { (it + 9).toByte() })
        withIolite(signer = signer) { iolite ->
            val query = Query.authorActivity(signer.publicKey, 20)
            assertEquals(
                listOf(
                    Filter(authors = listOf(signer.publicKey), kinds = listOf(Kinds.Comment), tags = mapOf("K" to listOf("32267")), limit = 20),
                    Filter(kinds = listOf(Kinds.Zap), tags = mapOf("P" to listOf(signer.publicKey)), limit = 20),
                ),
                query.filters,
            )
            assertEquals(listOf(signer.publicKey), query.outboxAuthors)
            val coordinate = AppCoordinate("cd".repeat(32), "com.example.app")
            val mine = signer.sign(1_700_000_000, Kinds.Comment, listOf(listOf("A", coordinate.toString()), listOf("i", "com.example.app")), "mine")
            val onStack = signer.sign(1_700_000_050, Kinds.Comment, listOf(listOf("A", "${Kinds.AppStack}:${"ab".repeat(32)}:privacy")), "on a stack")
            val request = JSONObject().put("kind", 9734).put("pubkey", signer.publicKey)
                .put("tags", JSONArray().put(JSONArray().put("a").put(coordinate.toString()))).toString()
            val receipt = wallet.sign(1_700_000_100, Kinds.Zap, listOf(listOf("amount", "21000"), listOf("description", request)), "")
            val theirs = wallet.sign(1_700_000_200, Kinds.Zap, listOf(listOf("i", "com.example.app"), listOf("amount", "21000")), "")
            iolite.ingest(listOf(mine, onStack, receipt, theirs))
            val activity = iolite.query(query).first { it.items.comments.isNotEmpty() && it.items.zaps.isNotEmpty() }.items
            assertEquals(listOf(mine.id), activity.comments.map { it.eventId })
            assertEquals(listOf(receipt.id), activity.zaps.map { it.eventId })
        }
    }

    @Test
    fun proofExpiryClearsAppPubkey() {
        val dir = File("build/tmp/iolite-c1-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        val appId = ByteArray(32) { 1 }
        val cert = ByteArray(32) { 2 }
        val pubkey = Hex.decode(LocalSigner(SECRET).publicKey)
        store.write { tx ->
            tx.db.prepare(
                """
                INSERT INTO apps (
                    id, catalog_id, app_id, certificate_hash, app_event_created_at, pubkey, event_pubkey,
                    name, summary, repository, version, version_code, channel, metadata
                ) VALUES (?, 1, 'com.example.app', ?, 1, ?, ?, 'Example', '', NULL, '1.0', 1, 'main', '{}')
                """.trimIndent(),
            ).use { statement ->
                statement.bindBlob(1, appId)
                statement.bindBlob(2, cert)
                statement.bindBlob(3, pubkey)
                statement.bindBlob(4, pubkey)
                statement.step()
            }
            tx.db.prepare(
                """
                INSERT INTO certificate_proofs (
                    id, catalog_id, certificate_hash, pubkey, event_id, created_at, expiry, revoked, delegations
                ) VALUES (?, 1, ?, ?, ?, 50, 150, 0, '[]')
                """.trimIndent(),
            ).use { statement ->
                statement.bindBlob(1, ByteArray(32) { 3 })
                statement.bindBlob(2, cert)
                statement.bindBlob(3, pubkey)
                statement.bindBlob(4, ByteArray(32) { 4 })
                statement.step()
            }
        }
        store.recomputeProofs(now = 100L)
        assertEquals(Hex.encode(pubkey), store.app("com.example.app")!!.proofPubkey)
        assertTrue(store.app("com.example.app")!!.isVerified)
        store.recomputeProofs(now = 200L)
        assertNull(store.app("com.example.app")!!.proofPubkey)
        assertEquals(150L, store.nextProofExpiry(100L))
        store.close()
    }

    @Test
    fun appSearchMatchesNameAndAppIdPrefix() {
        val dir = File("build/tmp/iolite-search-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        insertApp(store, 1, "com.example.app", "Zapstore", vector = null)
        assertEquals(listOf("com.example.app"), store.apps(AppFilter(prefix = "zap")).map { it.appId })
        assertEquals(emptyList<AppRecord>(), store.apps(AppFilter(prefix = "example")))
        assertEquals(listOf("com.example.app"), store.apps(AppFilter(prefix = "com.example")).map { it.appId })
        assertEquals(listOf("com.example.app"), store.apps(AppFilter(prefix = "COM.EXAMPLE")).map { it.appId })
        assertEquals(emptyList<AppRecord>(), store.apps(AppFilter(prefix = "com_example")))
        assertEquals(listOf("com.example.app"), store.apps(AppFilter(search = "example")).map { it.appId })
        store.close()
    }

    @Test
    fun hardFactsFilterAndExcludeAndRepositoryMatchesOnlyTheRepository() {
        val dir = File("build/tmp/iolite-hard-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        insertApp(store, 1, "app.chat", "Chat", vector = null)
        insertApp(store, 2, "app.chatgoogle", "Chat Google", vector = null)
        insertApp(store, 3, "app.chatplain", "Chat Plain", vector = null)
        store.write { tx ->
            tx.db.execSQL("UPDATE apps SET fact_bits = ${FACT_OFFLINE or FACT_SOURCE_AVAILABLE}, repository = 'https://github.com/a/chat.git' WHERE app_id = 'app.chat'")
            tx.db.execSQL("UPDATE apps SET fact_bits = ${FACT_OFFLINE or FACT_GOOGLE} WHERE app_id = 'app.chatgoogle'")
        }
        assertEquals(
            listOf("app.chat", "app.chatgoogle"),
            store.apps(AppFilter(search = "chat", hard = FACT_OFFLINE)).map { it.appId },
        )
        assertEquals(
            listOf("app.chat", "app.chatplain"),
            store.apps(AppFilter(search = "chat", exclude = FACT_GOOGLE)).map { it.appId },
        )
        assertEquals(listOf("app.chat"), store.apps(AppFilter(repository = "github.com/a/chat")).map { it.appId })
        assertEquals(emptyList<AppRecord>(), store.apps(AppFilter(repository = "github.com/a/other")))
        store.close()
    }

    @Test
    fun appSearchRanksVectors() {
        val dir = File("build/tmp/iolite-search-vec-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        val close = ByteArray(VECTOR_DIMS) { 20 }
        val far = ByteArray(VECTOR_DIMS) { 1 }
        val opposite = ByteArray(VECTOR_DIMS) { -20 }
        insertApp(store, 1, "app.map", "Map", opposite)
        insertApp(store, 2, "app.maple", "Maple", vector = null)
        insertApp(store, 3, "app.atlas", "Atlas", close)
        insertApp(store, 4, "app.noise", "Noise", far)
        val vector = ByteArray(VECTOR_DIMS) { 20 }
        assertEquals(
            listOf("app.map", "app.atlas", "app.maple"),
            store.apps(AppFilter(search = "map", queryVector = vector)).map { it.appId },
        )
        assertEquals(listOf("app.atlas"), store.apps(AppFilter(search = "nope", queryVector = vector)).map { it.appId })
        assertEquals(listOf("app.map", "app.maple"), store.apps(AppFilter(search = "map")).map { it.appId })
        assertEquals(listOf("app.map"), store.apps(AppFilter(search = "map", queryVector = vector, limit = 1)).map { it.appId })
        store.close()
    }

    @Test
    fun hardFactFilterDropsUnknownAndDoesNotKeepAWeakVector() {
        val dir = File("build/tmp/iolite-search-hard-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        val opposite = ByteArray(VECTOR_DIMS) { -20 }
        val close = ByteArray(VECTOR_DIMS) { 20 }
        insertApp(store, 1, "app.closed", "Closed", close)
        insertApp(store, 2, "app.foss", "Noise", opposite)
        setFactBits(store, "app.foss", FACT_SOURCE_AVAILABLE)
        assertEquals(listOf("app.foss"), store.apps(AppFilter(hard = FACT_SOURCE_AVAILABLE)).map { it.appId })
        val vector = ByteArray(VECTOR_DIMS) { 20 }
        // A hard filter narrows. It does not keep an app whose vector is below the floor when the words miss.
        assertEquals(
            emptyList<String>(),
            store.apps(AppFilter(search = "nope", queryVector = vector, hard = FACT_SOURCE_AVAILABLE)).map { it.appId },
        )
        store.close()
    }

    @Test
    fun softAndPenaltyReorderNameMatches() {
        val dir = File("build/tmp/iolite-search-soft-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        insertApp(store, 1, "app.map", "Map", vector = null)
        insertApp(store, 2, "app.maple", "Maple", vector = null)
        setFactBits(store, "app.maple", FACT_OFFLINE or FACT_GOOGLE)
        assertEquals(
            listOf("app.maple", "app.map"),
            store.apps(AppFilter(search = "ma", soft = FACT_OFFLINE)).map { it.appId },
        )
        assertEquals(
            listOf("app.map", "app.maple"),
            store.apps(AppFilter(search = "ma", penalty = FACT_GOOGLE)).map { it.appId },
        )
        store.close()
    }

    @Test
    fun hardBoostRaisesOfflineAndKeepsTheRest() {
        val dir = File("build/tmp/iolite-search-boost-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        val query = ByteArray(VECTOR_DIMS) { 20 }
        insertApp(store, 1, "app.near", "Near", ByteArray(VECTOR_DIMS) { 20 })
        insertApp(store, 2, "app.far", "Far", ByteArray(VECTOR_DIMS) { 18 })
        setFactBits(store, "app.far", FACT_OFFLINE)
        assertEquals(
            listOf("app.near", "app.far"),
            store.apps(AppFilter(search = "zz", queryVector = query, soft = FACT_OFFLINE)).map { it.appId },
        )
        assertEquals(
            listOf("app.far", "app.near"),
            store.apps(AppFilter(search = "zz", queryVector = query, boost = FACT_OFFLINE)).map { it.appId },
        )
        store.close()
    }

    @Test
    fun appLimitReturnsNewestRows() {
        val dir = File("build/tmp/iolite-limit-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        val pubkey = Hex.decode(LocalSigner(SECRET).publicKey)
        store.write { tx ->
            repeat(25) { index ->
                tx.db.prepare(
                    """
                    INSERT INTO apps (
                        id, catalog_id, app_id, certificate_hash, app_event_created_at, pubkey, event_pubkey,
                        name, summary, repository, version, version_code, channel, metadata
                    ) VALUES (?, 1, ?, ?, ?, ?, ?, ?, '', NULL, '1.0', 1, 'main', '{}')
                    """.trimIndent(),
                ).use { statement ->
                    statement.bindBlob(1, ByteArray(32) { index.toByte() })
                    statement.bindText(2, "app.$index")
                    statement.bindBlob(3, ByteArray(32) { 2 })
                    statement.bindLong(4, index + 1L)
                    statement.bindBlob(5, pubkey)
                    statement.bindBlob(6, pubkey)
                    statement.bindText(7, "App $index")
                    statement.step()
                }
            }
        }
        val page = store.apps(AppFilter(limit = 20))
        assertEquals(20, page.size)
        assertEquals((24 downTo 5).map { "app.$it" }, page.map { it.appId })
        store.close()
    }

    @Test
    fun newestReleaseOrdersByReleaseTimeAndFallsBackToTheListing() {
        val dir = File("build/tmp/iolite-release-order-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        store.insertFixtureCatalog()
        // Listed long ago, released just now.
        insertListing(store, 1, "app.shipped", listedAt = 1, metadata = """{"release_created_at":500}""")
        // Listed recently, released earlier.
        insertListing(store, 2, "app.listed", listedAt = 400, metadata = """{"release_created_at":300}""")
        // Stored before releases were kept: its listing time stands in.
        insertListing(store, 3, "app.legacy", listedAt = 350, metadata = "{}")

        assertEquals("listing order is the default", listOf("app.listed", "app.legacy", "app.shipped"), store.apps().map { it.appId })
        assertEquals(
            listOf("app.shipped", "app.legacy", "app.listed"),
            store.apps(AppFilter(newestRelease = true)).map { it.appId },
        )
        assertEquals(
            "the limit keeps the newest releases, not the newest listings",
            listOf("app.shipped", "app.legacy"),
            store.apps(AppFilter(newestRelease = true, limit = 2)).map { it.appId },
        )
        store.close()
    }

    @Test
    fun wipeAndCloseTruncateWal() {
        val dir = File("build/tmp/iolite-wal-${System.nanoTime()}").apply { mkdirs() }
        val db = File(dir, "iolite.db")
        val wal = File("${db.path}-wal")
        val store = jdbcStore(db.absolutePath)
        store.insertFixtureCatalog()
        val pubkey = Hex.decode(LocalSigner(SECRET).publicKey)
        store.write { tx ->
            repeat(40) { index ->
                tx.db.prepare(
                    """
                    INSERT INTO apps (
                        id, catalog_id, app_id, certificate_hash, app_event_created_at, pubkey, event_pubkey,
                        name, summary, repository, version, version_code, channel, metadata
                    ) VALUES (?, 1, ?, ?, ?, ?, ?, ?, '', NULL, '1.0', 1, 'main', '{}')
                    """.trimIndent(),
                ).use { statement ->
                    statement.bindBlob(1, ByteArray(32) { index.toByte() })
                    statement.bindText(2, "app.$index")
                    statement.bindBlob(3, ByteArray(32) { 2 })
                    statement.bindLong(4, index + 1L)
                    statement.bindBlob(5, pubkey)
                    statement.bindBlob(6, pubkey)
                    statement.bindText(7, "App $index")
                    statement.step()
                }
            }
        }
        store.wipe()
        assertTrue(!wal.exists() || wal.length() == 0L)
        store.write { tx ->
            tx.db.execSQL("UPDATE catalogs SET epoch = 1")
            tx.touch(Table.Catalogs)
        }
        store.close()
        assertTrue(!wal.exists() || wal.length() == 0L)
    }

    @Test
    fun ingestBatchCommitsTogether() {
        val dir = File("build/tmp/iolite-batch-${System.nanoTime()}").apply { mkdirs() }
        val store = jdbcStore(File(dir, "iolite.db").absolutePath)
        val signer = LocalSigner(SECRET)
        val device = DeviceProfile(listOf("arm64-v8a"), 34)
        val first = runBlocking { signer.sign(1, Kinds.Profile, emptyList(), """{"name":"Ada"}""") }
        val second = runBlocking { signer.sign(2, Kinds.Profile, emptyList(), """{"name":"Bob"}""") }
        assertEquals(2, store.ingest(listOf(first, second), IngestContext(device, signer)))
        val profile = store.profiles(listOf(signer.publicKey)).getValue(signer.publicKey)
        assertEquals("Bob", profile.name)
        assertEquals(second.id, profile.eventId)
        store.close()
    }

    private suspend fun withIolite(
        signer: LocalSigner,
        http: HttpTransport? = null,
        config: IoliteConfig = IoliteConfig(eoseGrace = 5.milliseconds, oneShotTimeout = 2.seconds),
        nowMillis: () -> Long = { System.currentTimeMillis() },
        block: suspend (Iolite) -> Unit,
    ) {
        val dir = File("build/tmp/iolite-contracts-${System.nanoTime()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob())
        val iolite = Iolite.createForTesting(
            databasePath = File(dir, "iolite.db").absolutePath,
            parentScope = scope,
            config = config,
            http = http,
            signer = signer,
            nowMillis = nowMillis,
            openConnection = ::JdbcSqliteConnection,
        )
        try {
            block(iolite)
        } finally {
            iolite.close()
            scope.coroutineContext.job.cancel()
        }
    }

    private fun setFactBits(store: IoliteStore, appId: String, bits: Int) {
        store.write { tx ->
            tx.db.prepare("UPDATE apps SET fact_bits = ? WHERE app_id = ?").use { statement ->
                statement.bindLong(1, bits.toLong())
                statement.bindText(2, appId)
                statement.step()
            }
        }
    }

    private fun insertListing(store: IoliteStore, index: Int, appId: String, listedAt: Long, metadata: String) {
        val pubkey = Hex.decode(LocalSigner(SECRET).publicKey)
        store.write { tx ->
            tx.db.prepare(
                """
                INSERT INTO apps (
                    id, catalog_id, app_id, certificate_hash, app_event_created_at, pubkey, event_pubkey,
                    name, summary, repository, version, version_code, channel, metadata
                ) VALUES (?, 1, ?, ?, ?, ?, ?, ?, '', NULL, '1.0', 1, 'main', ?)
                """.trimIndent(),
            ).use { statement ->
                statement.bindBlob(1, ByteArray(32) { index.toByte() })
                statement.bindText(2, appId)
                statement.bindBlob(3, ByteArray(32) { 2 })
                statement.bindLong(4, listedAt)
                statement.bindBlob(5, pubkey)
                statement.bindBlob(6, pubkey)
                statement.bindText(7, appId)
                statement.bindText(8, metadata)
                statement.step()
            }
        }
    }

    private fun insertApp(store: IoliteStore, index: Int, appId: String, name: String, vector: ByteArray?) {
        val pubkey = Hex.decode(LocalSigner(SECRET).publicKey)
        val id = ByteArray(32) { index.toByte() }
        store.write { tx ->
            tx.db.prepare(
                """
                INSERT INTO apps (
                    id, catalog_id, app_id, certificate_hash, app_event_created_at, pubkey, event_pubkey,
                    name, summary, repository, version, version_code, channel, metadata
                ) VALUES (?, 1, ?, ?, ?, ?, ?, ?, 'example summary', NULL, '1.0', 1, 'main', '{}')
                """.trimIndent(),
            ).use { statement ->
                statement.bindBlob(1, id)
                statement.bindText(2, appId)
                statement.bindBlob(3, ByteArray(32) { 2 })
                statement.bindLong(4, index.toLong())
                statement.bindBlob(5, pubkey)
                statement.bindBlob(6, pubkey)
                statement.bindText(7, name)
                statement.step()
            }
            if (vector != null) {
                tx.db.prepare("INSERT INTO apps_search (id, vector) VALUES (?, ?)").use { statement ->
                    statement.bindBlob(1, id)
                    statement.bindBlob(2, vector)
                    statement.step()
                }
            }
        }
    }

    companion object {
        private val SECRET = Hex.decode("0000000000000000000000000000000000000000000000000000000000000001")
        private val KEY_A = "aa".repeat(32)
        private val KEY_B = "bb".repeat(32)
        private val KEY_C = "cc".repeat(32)
    }
}

fun IoliteStore.insertFixtureCatalog() {
    write { tx ->
        tx.db.prepare(
            """
            INSERT INTO catalogs (id, relay_url, position, is_private, epoch, endpoints)
            VALUES (1, 'ws://127.0.0.1:3334', 0, 0, 0, '["ws://127.0.0.1:3334"]')
            """.trimIndent(),
        ).use { it.step() }
    }
}
