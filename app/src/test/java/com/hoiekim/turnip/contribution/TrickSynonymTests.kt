package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.nameclips.NamingSuggestions
import com.hoiekim.turnip.personalization.PersonalSuggestions
import com.hoiekim.turnip.profile.Trick
import com.hoiekim.turnip.profile.TrickNaming
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * The user's own synonyms over the farm's vocabulary (`docs/PROFILE_DESIGN.md` §4.5): what they group, what they leave
 * the farm's, and what goes to the farm as a suggestion.
 */
class TrickSynonymTests {
    private val seed = TrickVocabulary.seed

    private fun synonym(name: String, sameAs: String): TrickSynonym = TrickSynonym(name = name, sameAs = sameAs)

    // Merging

    /**
     * Two of the farm's tricks become one: every spelling of the merged trick resolves to the kept one, and the farm
     * still knows each of them.
     */
    @Test
    fun mergingTwoOfTheFarmsTricksMovesEverySpelling() {
        val merged = seed.merging(listOf(synonym("cork", "cartfull")))
        assertEquals("cartfull", merged.canonicalName("Corkscrew"))
        assertEquals("cartfull", merged.canonicalName("cork"))
        assertEquals(listOf("cartfull", "gainer", "hook", "scoot"), merged.names(""))
        assertTrue(merged.knows("corkscrew"))
        assertTrue(merged.personalSpellings.isEmpty())
        assertEquals(seed.taxonomyVersion, merged.taxonomyVersion)
    }

    /**
     * A name the farm lacks joins the trick on this device only: it groups, but it isn't a name the farm accepts, and
     * a pick of it is typed.
     */
    @Test
    fun aNameTheFarmLacksGroupsButStaysTheUsersOwn() {
        val merged = seed.merging(listOf(synonym("Cartwheel Full Twist", "cartfull")))
        assertEquals("cartfull", merged.canonicalName("cartwheel  full twist"))
        assertFalse(merged.knows("cartwheel full twist"))
        assertTrue(merged.knows("cartfull"))
        assertTrue(merged.isPersonal("CARTWHEEL FULL TWIST"))
        assertEquals(LabelOrigin.typed, NamingSuggestions.origin("cartwheel full twist", vocabulary = merged))
        assertEquals(LabelOrigin.vocabulary, NamingSuggestions.origin("cartfull", vocabulary = merged))
        assertEquals(listOf("cartfull"), merged.names("wheel"))
    }

    /**
     * Keeping the user's own name makes it the trick's canonical name here, and the farm's names its spellings. "Did
     * you mean" never offers it: the replacement counts as a farm pick.
     */
    @Test
    fun keepingTheUsersOwnNameNeverOffersItAsACorrection() {
        val merged = seed.merging(listOf(synonym("cartfull", "cartwheel full twist")))
        assertEquals("cartwheel full twist", merged.canonicalName("cartfull"))
        assertTrue(merged.knows("cartfull"))
        assertFalse(merged.knows("cartwheel full twist"))
        assertEquals(LabelOrigin.typed, NamingSuggestions.origin("cartwheel full twist", vocabulary = merged))
        assertNull(merged.suggestedCorrection("cartfull"))
        assertNull(merged.suggestedCorrection("cartwheel ful twist"))
        assertEquals("cork", merged.suggestedCorrection("corkscrew"))
    }

    /** Synonyms apply in order, so a chain puts all three names in one trick. */
    @Test
    fun synonymsChain() {
        val merged = seed.merging(listOf(synonym("raiz", "gainer"), synonym("gainer", "hook")))
        assertEquals("hook", merged.canonicalName("raiz"))
        assertEquals("hook", merged.canonicalName("gainer"))
        assertEquals(listOf("hook"), TrickNaming.tricks("raiz - gainer", vocabulary = merged).map { it.name })
    }

    /** Names already one trick, as once the farm has merged them too, or one name twice, change nothing. */
    @Test
    fun aSynonymTheVocabularyAlreadyHasChangesNothing() {
        assertEquals(seed, seed.merging(listOf(synonym("corkscrew", "cork"))))
        assertEquals(seed, seed.merging(listOf(synonym("Raiz", "raiz "))))
        assertEquals(seed, seed.merging(listOf(synonym(" ", "cork"))))
    }

    // The farm's request

    @Test
    fun synonymBatchesKeepWhatTheFarmAccepts() {
        val long = "x".repeat(65)
        val batch = SynonymCandidates.batch(
            listOf(
                synonym(" Cartwheel Full Twist ", "cartfull"),
                synonym("cartwheel full twist", "CARTFULL"),
                synonym("raiz", "Raiz"),
                synonym("", "cork"),
                synonym(long, "cork"),
                synonym("cartfull", "cartwheel full twist"),
            ),
        )
        assertEquals(
            listOf(synonym("Cartwheel Full Twist", "cartfull"), synonym("cartfull", "cartwheel full twist")),
            batch,
        )
        val many = (0 until 25).map { synonym("trick $it", "cork") }
        assertEquals(SynonymCandidates.maximumCount, SynonymCandidates.batch(many).size)
    }

    // Suggestions

    private fun ordered(
        draft: String = "",
        given: List<ClipName> = emptyList(),
        used: List<String> = emptyList(),
        belowBar: List<String> = emptyList(),
        recent: List<String> = emptyList(),
        vocabulary: TrickVocabulary = TrickVocabulary.seed,
    ): List<String> = NamingSuggestions.ordered(
        draft = draft,
        given = given,
        suggested = PersonalSuggestions(used = used, belowBar = belowBar).withRecent(recent),
        vocabulary = vocabulary,
    )

    /** The user's recent names follow the video's own and the model's below-bar names, and lead the rest. */
    @Test
    fun recentNamesFollowTheVideosAndLeadTheVocabulary() {
        assertEquals(
            listOf("hook", "gainer", "raiz", "scoot", "cartfull", "cork"),
            ordered(used = listOf("hook"), belowBar = listOf("gainer"), recent = listOf("raiz", "hook", "scoot")),
        )
    }

    @Test
    fun recentNamesFollowTheDraft() {
        assertEquals(listOf("raiz"), ordered(draft = "ra", recent = listOf("raiz", "scoot")))
    }

    @Test
    fun aRecentNameTheClipHasIsLeftOut() {
        assertEquals(
            listOf("gainer", "cartfull", "cork", "hook", "scoot"),
            ordered(given = listOf(ClipName("Raiz", LabelOrigin.typed)), recent = listOf("raiz", "gainer")),
        )
    }
}

/**
 * `VocabularyStore`'s synonyms: kept across launches, laid over every vocabulary it adopts, and sent to the farm while
 * the user contributes.
 */
class VocabularyStoreSynonymTests {
    private lateinit var directory: File

    @Before
    fun setUp() {
        directory = File(Files.createTempDirectory("turnip-synonyms-test-").toFile(), "store")
    }

    @After
    fun tearDown() {
        directory.parentFile.deleteRecursively()
    }

    private val synonymsURL: File
        get() = File(directory, "synonyms.json")
    private val cacheURL: File
        get() = File(directory, "vocabulary.json")

    private fun store(farm: ScriptedFarm? = null): VocabularyStore =
        VocabularyStore(client = farm?.client, cacheURL = cacheURL, synonymsURL = synonymsURL)

    private fun account(farm: ScriptedFarm, signedIn: Boolean = true): FarmAccount {
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        credentials.agreeAndRecordOnFarm()
        if (!signedIn) credentials.signedOut()
        return FarmAccount(client = farm.client, credentials = credentials)
    }

    private val fullTwist = TrickSynonym(name = "cartwheel full twist", sameAs = "cartfull")

    @Test
    fun aSynonymGroupsAtOnceAndSurvivesARelaunch() {
        val vocabulary = store()
        vocabulary.addSynonym(fullTwist, suggest = false)
        assertEquals("cartfull", vocabulary.current.canonicalName("cartwheel full twist"))
        assertNull("the farm's own stays as fetched", vocabulary.farm.canonicalName("cartwheel full twist"))
        assertEquals(listOf(fullTwist), vocabulary.synonyms(Trick(key = "cartfull", name = "cartfull")))

        val relaunched = store()
        assertEquals(listOf(fullTwist), relaunched.synonyms)
        assertEquals(vocabulary.current, relaunched.current)

        relaunched.removeSynonym(fullTwist)
        assertNull(relaunched.current.canonicalName("cartwheel full twist"))
        assertEquals(emptyList<TrickSynonym>(), store().synonyms)
    }

    /** Names the vocabulary already has as one trick add no synonym. */
    @Test
    fun aSynonymAlreadyInTheVocabularyIsNotKept() {
        val vocabulary = store()
        vocabulary.addSynonym(TrickSynonym(name = "corkscrew", sameAs = "cork"), suggest = true)
        assertEquals(emptyList<TrickSynonym>(), vocabulary.synonyms)
    }

    /** A newer vocabulary from the farm comes in under the user's synonyms. */
    @Test
    fun aNewerVocabularyKeepsTheUsersSynonyms() = runBlocking {
        val newer = """{"taxonomy_version":4,"vocabulary":[{"canonical":"cartfull","aliases":["cartfull"]},""" +
            """{"canonical":"raiz","aliases":["raiz"]}]}"""
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 200, body = newer)))
        val vocabulary = store(farm)
        vocabulary.addSynonym(fullTwist, suggest = false)
        vocabulary.refreshIfStale()
        assertEquals(4, vocabulary.farm.taxonomyVersion)
        assertEquals("cartfull", vocabulary.current.canonicalName("cartwheel full twist"))
        assertEquals("raiz", vocabulary.current.canonicalName("raiz"))
    }

    /** A synonym made while contributing goes to the farm once, with the session. */
    @Test
    fun aSuggestedSynonymIsSentOnce() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 202, body = "")))
        val vocabulary = store(farm)
        vocabulary.addSynonym(fullTwist, suggest = true)
        vocabulary.sendSynonyms(account(farm), contributes = true)
        vocabulary.sendSynonyms(account(farm), contributes = true)

        assertEquals(listOf("POST /api/labels/synonyms"), farm.calls)
        val request = unwrap(farm.requests.firstOrNull())
        assertEquals("Bearer tok", request.header("Authorization"))
        assertEquals(
            """[{"name":"cartwheel full twist","same_as":"cartfull"}]""",
            request.jsonBody()["synonyms"].toString(),
        )
    }

    /** One made while not contributing stays on the device. */
    @Test
    fun aSynonymNotSuggestedIsNeverSent() = runBlocking {
        val farm = ScriptedFarm(emptyList())
        val vocabulary = store(farm)
        vocabulary.addSynonym(fullTwist, suggest = false)
        vocabulary.sendSynonyms(account(farm), contributes = true)
        assertEquals(emptyList<String>(), farm.calls)
    }

    /** Signed out, the suggestion waits; with contributing turned off, it is dropped. */
    @Test
    fun aWaitingSuggestionWaitsForASignInAndGoesWithContributing() = runBlocking {
        val farm = ScriptedFarm(emptyList())
        val vocabulary = store(farm)
        vocabulary.addSynonym(fullTwist, suggest = true)
        vocabulary.sendSynonyms(account(farm, signedIn = false), contributes = true)
        assertEquals(emptyList<String>(), farm.calls)

        vocabulary.sendSynonyms(account(farm), contributes = false)
        store(farm).sendSynonyms(account(farm), contributes = true)
        assertEquals("turning contributing off dropped the waiting suggestion", emptyList<String>(), farm.calls)
        assertEquals("the synonym itself stays", listOf(fullTwist), store(farm).synonyms)
    }

    /**
     * An unreachable farm keeps the suggestion for later, also across a relaunch; a refusal drops it; a dead session
     * signs out and keeps it.
     */
    @Test
    fun aFailedSendKeepsTheSuggestionUnlessTheFarmRefusedIt() = runBlocking {
        val farm = ScriptedFarm(emptyList())
        val vocabulary = store(farm)
        vocabulary.addSynonym(fullTwist, suggest = true)
        vocabulary.sendSynonyms(account(farm), contributes = true)

        val unauthenticated = """{"error":{"code":"UNAUTHENTICATED","message":"no"}}"""
        farm.script(listOf(ScriptedFarm.Reply(status = 401, body = unauthenticated)))
        val signedIn = account(farm)
        store(farm).sendSynonyms(signedIn, contributes = true)
        assertFalse(signedIn.isSignedIn)

        val refused = """{"error":{"code":"VALIDATION_ERROR","message":"no"}}"""
        farm.script(listOf(ScriptedFarm.Reply(status = 422, body = refused)))
        store(farm).sendSynonyms(account(farm), contributes = true)
        store(farm).sendSynonyms(account(farm), contributes = true)
        assertEquals(List(3) { "POST /api/labels/synonyms" }, farm.calls)
    }

    /**
     * A farm deployed before the endpoint answers 404: the pair waits for the farm that has it, so the order the app
     * and the farm ship in loses nothing.
     */
    @Test
    fun aFarmWithoutTheEndpointKeepsTheSuggestion() = runBlocking {
        val notFound = """{"error":{"code":"NOT_FOUND","message":"Not found"}}"""
        val farm = ScriptedFarm(
            listOf(ScriptedFarm.Reply(status = 404, body = notFound), ScriptedFarm.Reply(status = 202, body = "")),
        )
        val vocabulary = store(farm)
        vocabulary.addSynonym(fullTwist, suggest = true)
        vocabulary.sendSynonyms(account(farm), contributes = true)
        store(farm).sendSynonyms(account(farm), contributes = true)
        store(farm).sendSynonyms(account(farm), contributes = true)
        assertEquals(List(2) { "POST /api/labels/synonyms" }, farm.calls)
    }

    @Test
    fun onlyARefusalAnotherTryWouldGetAgainDropsASuggestion() {
        assertTrue(VocabularyStore.refusesForGood(FarmError.Rejected(code = "VALIDATION_ERROR", message = "")))
        assertTrue(VocabularyStore.refusesForGood(FarmError.AccountBlocked))
        assertTrue(VocabularyStore.refusesForGood(FarmError.Http(status = 400)))
        assertFalse(VocabularyStore.refusesForGood(FarmError.Rejected(code = "NOT_FOUND", message = "")))
        for (status in listOf(404, 408, 429, 500, 503)) {
            assertFalse("$status", VocabularyStore.refusesForGood(FarmError.Http(status = status)))
        }
        assertFalse(VocabularyStore.refusesForGood(FarmError.RateLimited(retryAfter = null)))
        assertFalse(VocabularyStore.refusesForGood(IOException("The Internet connection appears to be offline.")))
    }
}
