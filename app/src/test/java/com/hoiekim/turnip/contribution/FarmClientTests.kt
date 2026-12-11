package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.HttpRequest
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

class FarmClientTests {
    private val videoID = "ab".repeat(32)
    private val clipID = UUID.fromString("8F0E2C4A-1B2D-4E5F-9A0B-1C2D3E4F5A6B")

    private fun json(request: HttpRequest): JsonObject = request.jsonBody()

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.int

    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.boolean

    private fun labels(vararg pairs: Pair<String, String>): JsonArray = JsonArray(
        pairs.map { (name, origin) ->
            buildJsonObject {
                put("name", name)
                put("origin", origin)
            }
        },
    )

    /**
     * iOS sends the Apple credential to `POST /api/auth/apple`; Android sends the Google ID token, with the raw nonce
     * whose hash went on the Google request, to `POST /api/auth/google`.
     */
    @Test
    fun signInSendsTheGoogleCredentialAndReadsTheSession() = runBlocking {
        val farm = ScriptedFarm(
            listOf(
                ScriptedFarm.Reply(
                    status = 200,
                    body = """{"session_token":"tok","expires_at":"2027-01-01T00:00:00Z"}""",
                ),
            ),
        )
        val grant = farm.client.signIn(idToken = "id", nonce = "raw")

        assertEquals("tok", grant.sessionToken)
        val request = unwrap(farm.requests.firstOrNull())
        assertEquals("https://farm.test/api/auth/google", request.url.toString())
        assertEquals("POST", request.method)
        assertNull(request.header("Authorization"))
        val body = json(request)
        assertEquals(2, body.size)
        assertEquals("id", body.string("id_token"))
        assertEquals("raw", body.string("nonce"))
    }

    /**
     * Clip ids go out lowercase and the provenance defaults of a heuristic clip go out explicitly; the session rides
     * in the header and the source key in the clip.
     */
    @Test
    fun clipBatchMatchesTheFarmsShape() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 200, body = """{"clips":[]}""")))
        val clip = ClipSubmission(
            clipID = clipID,
            sourceID = videoID,
            sourceKey = "key",
            startFrame = 12,
            endFrame = 28,
            autoDetected = true,
            labels = listOf(ClipName("cork", LabelOrigin.vocabulary)),
        )
        farm.client.submitClips(listOf(clip), session = "tok")

        val request = unwrap(farm.requests.firstOrNull())
        assertEquals("Bearer tok", request.header("Authorization"))
        val sent = json(request)["clips"]!!.jsonArray.first().jsonObject
        assertEquals("8f0e2c4a-1b2d-4e5f-9a0b-1c2d3e4f5a6b", sent.string("clip_id"))
        assertEquals(videoID, sent.string("source_id"))
        assertEquals("key", sent.string("source_key"))
        assertEquals(12, sent.int("start_frame"))
        assertEquals(28, sent.int("end_frame"))
        assertEquals(true, sent.bool("auto_detected"))
        assertEquals(JsonArray(emptyList()), sent["suggested_names"])
        assertEquals(false, sent.bool("suggestions_withheld"))
        assertEquals(JsonNull, sent["proposal_model_version"])
        assertEquals(labels("cork" to "vocabulary"), sent["labels"])
    }

    @Test
    fun sourceReadsSendTheKeyAsAHeader() = runBlocking {
        val farm = ScriptedFarm(
            listOf(
                ScriptedFarm.Reply(
                    status = 200,
                    body = """{"source":{"id":"x","frame_count":3,"sha256":null},"clips":[]}""",
                ),
            ),
        )
        farm.client.source(id = videoID, key = "key", session = "tok")
        assertEquals("key", farm.requests.firstOrNull()?.header("Source-Key"))
        assertEquals("/api/sources/$videoID", farm.requests.firstOrNull()?.url?.path)
    }

    @Test
    fun farmErrorsMapToTheCasesTheAppHandles() = runBlocking {
        val cases: List<Pair<ScriptedFarm.Reply, FarmError>> = listOf(
            ScriptedFarm.Reply(409, """{"error":{"code":"SOURCE_ALREADY_CLAIMED","message":"m","details":{}}}""") to
                FarmError.SourceAlreadyClaimed,
            ScriptedFarm.Reply(401, """{"error":{"code":"UNAUTHENTICATED","message":"m","details":{}}}""") to
                FarmError.Unauthenticated,
            ScriptedFarm.Reply(401, "") to FarmError.Unauthenticated,
            ScriptedFarm.Reply(
                429,
                """{"error":{"code":"RATE_LIMITED","message":"m"}}""",
                headers = mapOf("Retry-After" to "7"),
            ) to FarmError.RateLimited(retryAfter = 7.0),
            ScriptedFarm.Reply(422, """{"error":{"code":"VALIDATION_ERROR","message":"bad end_frame"}}""") to
                FarmError.Rejected(code = "VALIDATION_ERROR", message = "bad end_frame"),
            ScriptedFarm.Reply(
                422,
                """{"error":{"code":"UNKNOWN_LABEL","message":"m","details":{"field":"labels","names":["raiz"]}}}""",
            ) to FarmError.UnknownLabel(names = listOf("raiz")),
            ScriptedFarm.Reply(403, """{"error":{"code":"CONSENT_REQUIRED","message":"m","details":{}}}""") to
                FarmError.ConsentRequired,
            ScriptedFarm.Reply(403, """{"error":{"code":"REGION_UNAVAILABLE","message":"m"}}""") to
                FarmError.RegionUnavailable,
            ScriptedFarm.Reply(502, "<html>") to FarmError.Http(status = 502),
        )
        for ((reply, expected) in cases) {
            val error = caught("expected $expected") { ScriptedFarm(listOf(reply)).client.currentTaxonomy() }
            assertEquals(expected, error)
        }
    }

    @Test
    fun malformedAndOutOfRangeRetryAfterHeadersAreClampedOrIgnored() = runBlocking {
        val cases: List<Pair<String, TimeInterval?>> = listOf(
            "-1" to null,
            "0" to null,
            "-0.0" to null,
            "nan" to null,
            "inf" to null,
            "-inf" to null,
            "not-a-number" to null,
            "0.5" to 1.0,
            " 7 " to 7.0,
            "7200" to 3600.0,
            "1e30" to 3600.0,
        )
        for ((header, expected) in cases) {
            val reply = ScriptedFarm.Reply(
                status = 429,
                body = """{"error":{"code":"RATE_LIMITED","message":"m"}}""",
                headers = mapOf("Retry-After" to header),
            )
            val error = caught("expected rateLimited for Retry-After: $header") {
                ScriptedFarm(listOf(reply)).client.currentTaxonomy()
            }
            assertEquals("header: $header", FarmError.RateLimited(retryAfter = expected), error)
        }
    }

    @Test
    fun suggestedNamesGoOnTheirOwn() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 202, body = "")))
        farm.client.suggestLabels(listOf("raiz", "butterfly twist"), session = "tok")

        val request = unwrap(farm.requests.firstOrNull())
        assertEquals("https://farm.test/api/labels/candidates", request.url.toString())
        assertEquals("POST", request.method)
        assertEquals("Bearer tok", request.header("Authorization"))
        val body = json(request)
        assertEquals(1, body.size)
        assertEquals(JsonArray(listOf(JsonPrimitive("raiz"), JsonPrimitive("butterfly twist"))), body["names"])
    }

    @Test
    fun suggestedSynonymsGoOnTheirOwn() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 202, body = "")))
        farm.client.suggestSynonyms(
            listOf(TrickSynonym(name = "cartwheel full twist", sameAs = "cartfull")),
            session = "tok",
        )

        val request = unwrap(farm.requests.firstOrNull())
        assertEquals("https://farm.test/api/labels/synonyms", request.url.toString())
        assertEquals("POST", request.method)
        assertEquals("Bearer tok", request.header("Authorization"))
        val body = json(request)
        assertEquals(1, body.size)
        val expected = JsonArray(
            listOf(
                buildJsonObject {
                    put("name", "cartwheel full twist")
                    put("same_as", "cartfull")
                },
            ),
        )
        assertEquals(expected, body["synonyms"])
    }

    /** With no country to read, `storefront_country` is left out rather than sent empty. */
    @Test
    fun consentSendsTheDisclosureVersionAndTheAgeConfirmation() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 204, body = "")))
        farm.client(storefrontCountry = null).recordConsent(disclosureVersion = 3, session = "tok")

        val request = unwrap(farm.requests.firstOrNull())
        assertEquals("https://farm.test/api/consent", request.url.toString())
        assertEquals("POST", request.method)
        assertEquals("Bearer tok", request.header("Authorization"))
        val body = json(request)
        assertEquals(2, body.size)
        assertEquals(3, body.int("disclosure_version"))
        assertEquals(true, body.bool("age_confirmed"))
        assertNull(body["storefront_country"])
    }

    @Test
    fun consentSendsTheStorefrontCountry() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 204, body = "")))
        farm.client(storefrontCountry = "USA").recordConsent(disclosureVersion = 3, session = "tok")

        val body = json(unwrap(farm.requests.firstOrNull()))
        assertEquals(3, body.size)
        assertEquals("USA", body.string("storefront_country"))
    }

    /**
     * Each source registration carries the device's country when there is one, and leaves the field out when there
     * isn't.
     */
    @Test
    fun sourceRegistrationSendsTheStorefrontCountryOnlyWhenThereIsOne() = runBlocking {
        val reply = ScriptedFarm.Reply(
            status = 200,
            body = """{"source_id":"$videoID","upload_url":"https://r2.test/put","blob_present":true}""",
        )
        val registration =
            SourceRegistrationRequest(videoID = videoID, sourceKey = "key", frameCount = 30, sampleRate = 10.0)
        for (country in listOf("KOR", null)) {
            val farm = ScriptedFarm(listOf(reply))
            farm.client(storefrontCountry = country).registerSource(registration, session = "tok")

            val body = json(unwrap(farm.requests.firstOrNull()))
            assertEquals(country, body.string("storefront_country"))
            assertEquals(country != null, body.containsKey("storefront_country"))
            assertEquals(videoID, body.string("video_id"))
        }
    }

    /**
     * Deletion always asks for the contributions to go too, so a farm that still offers keeping them deletes them like
     * a newer farm does; the session is the only credential.
     */
    @Test
    fun accountDeletionAsksToDeleteContributions() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 204, body = "")))
        farm.client.deleteAccount(session = "tok")

        val request = unwrap(farm.requests.firstOrNull())
        assertEquals("DELETE", request.method)
        assertEquals("/api/account", request.url.path)
        assertEquals("contributions=delete", request.url.query)
        assertEquals("Bearer tok", request.header("Authorization"))
        assertNull(request.body)
    }

    /** The confirmation says what deletion reaches, then repeats the disclosure. */
    @Test
    fun deletionConfirmationRepeatsTheDisclosure() {
        val message = ContributionDisclosure.deletionMessage
        assertTrue(message.startsWith(ContributionDisclosure.deletionSummary))
        assertTrue(message.endsWith(ContributionDisclosure.accountDeletion))
    }

    /** Deletion takes everything: nothing in the words says part of a contribution stays behind. */
    @Test
    fun deletionWordsPromiseNothingStays() {
        val words = listOf(ContributionDisclosure.deletionReach, ContributionDisclosure.deletionMessage)
            .joinToString(" ")
            .lowercase()
        assertFalse(words.contains("segment"))
        assertTrue(ContributionDisclosure.deletionReach.contains("30 days"))
    }

    @Test
    fun taxonomyDecodesTheFarmsVocabulary() = runBlocking {
        val farm = ScriptedFarm(
            listOf(
                ScriptedFarm.Reply(
                    status = 200,
                    body = """{"taxonomy_version":2,""" +
                        """"vocabulary":[{"canonical":"cork","aliases":["cork","corkscrew"]}]}""",
                ),
            ),
        )
        val vocabulary = farm.client.currentTaxonomy()
        assertEquals(2, vocabulary.taxonomyVersion)
        assertEquals("cork", vocabulary.canonicalName("Corkscrew"))
    }

    // Uploader

    private fun source(): SourceContribution = SourceContribution(
        videoID = videoID,
        pose = ContributionPose(sampleRate = 10f, slots = List(30) { List(51) { 0.5f } }),
        clips = listOf(
            ClipContribution(
                clipID = clipID,
                window = TrickWindow(startTime = 1.0, endTime = 2.0),
                autoDetected = true,
                names = listOf(ClipName("gainer", LabelOrigin.typed)),
            ),
        ),
    )

    private fun registration(blobPresent: Boolean): ScriptedFarm.Reply = ScriptedFarm.Reply(
        status = 200,
        body = """{"source_id":"$videoID","r2_key":"poses/x.tkp1.gz","upload_url":"https://r2.test/put",""" +
            """"upload_expires_at":"2026-10-06T08:00:00Z","blob_present":$blobPresent}""",
    )

    private val readBack = ScriptedFarm.Reply(
        status = 200,
        body = """{"source":{"id":"x","frame_count":30,"sha256":"d"},""" +
            """"clips":[{"id":"8f0e2c4a-1b2d-4e5f-9a0b-1c2d3e4f5a6b",""" +
            """"start_frame":10,"end_frame":20,"labels":[{"name":"gainer","origin":"typed"}]}]}""",
    )

    /**
     * Register, PUT, poll until ingest lands, send the clips, read back — in that order, with one key minted and
     * kept.
     */
    @Test
    fun uploadRunsTheProtocolInOrder() = runBlocking {
        val farm = ScriptedFarm(
            listOf(
                registration(blobPresent = false),
                ScriptedFarm.Reply(status = 200, body = ""),
                registration(blobPresent = false),
                registration(blobPresent = true),
                ScriptedFarm.Reply(status = 200, body = """{"clips":[]}"""),
                readBack,
            ),
        )
        val credentials = FarmCredentials(MemorySecrets())
        val uploader = ContributionUploader(client = farm.client, credentials = credentials)
        uploader.sleep = { }

        val stored = uploader.contribute(source(), session = "tok")

        assertEquals(listOf(listOf(ClipName("gainer", LabelOrigin.typed))), stored.clips.map { it.labels })
        assertEquals(
            listOf(
                "POST /api/sources", "PUT /put", "POST /api/sources", "POST /api/sources",
                "POST /api/clips", "GET /api/sources/$videoID",
            ),
            farm.requests.map { "${it.method} ${it.url.path}" },
        )
        val put = farm.requests[1]
        assertEquals("application/gzip", put.header("Content-Type"))
        // MD5, not an `x-amz-checksum-*` header, which the presigned URL doesn't sign.
        assertEquals(
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(unwrap(put.body))),
            put.header("Content-MD5"),
        )
        assertNull(put.header("x-amz-checksum-sha256"))
        val key = unwrap(credentials.sourceKey(videoID))
        assertEquals(43, key.length)
        assertEquals(key, json(farm.requests[0]).string("source_key"))
        assertEquals(30, json(farm.requests[0]).int("frame_count"))
        val clip = json(farm.requests[4])["clips"]!!.jsonArray.first().jsonObject
        assertEquals(10, clip.int("start_frame"))
        assertEquals(20, clip.int("end_frame"))
    }

    /**
     * A clip the trick model proposed goes out with how it was proposed. Without the model version the farm would
     * refuse its `origin: model` name.
     */
    @Test
    fun aModelProposedClipSendsItsProvenance() = runBlocking {
        val farm = ScriptedFarm(
            listOf(
                registration(blobPresent = true),
                ScriptedFarm.Reply(status = 200, body = """{"clips":[]}"""),
                readBack,
            ),
        )
        val uploader = ContributionUploader(client = farm.client, credentials = FarmCredentials(MemorySecrets()))
        uploader.sleep = { }
        val proposed = SourceContribution(
            videoID = videoID,
            pose = source().pose,
            clips = listOf(
                ClipContribution(
                    clipID = clipID,
                    window = TrickWindow(startTime = 1.0, endTime = 2.0),
                    autoDetected = true,
                    names = listOf(ClipName("gainer", LabelOrigin.model)),
                    proposal = ModelProposal(
                        modelVersion = "trick-v1.3",
                        suggestedNames = listOf("gainer", "cork"),
                        suggestionsWithheld = false,
                    ),
                ),
            ),
        )

        uploader.contribute(proposed, session = "tok")

        val clip = json(farm.requests[1])["clips"]!!.jsonArray.first().jsonObject
        assertEquals("trick-v1.3", clip.string("proposal_model_version"))
        assertEquals(JsonArray(listOf(JsonPrimitive("gainer"), JsonPrimitive("cork"))), clip["suggested_names"])
        assertEquals(false, clip.bool("suggestions_withheld"))
        assertEquals(labels("gainer" to "model"), clip["labels"])
    }

    /**
     * The sheet reports success only when the farm gave back every clip with the names it was sent with; a clip whose
     * names were dropped, as a farm that ignores label objects drops them, isn't.
     */
    @Test
    fun readBackCountsAClipOnlyWithTheNamesItWasSentWith() {
        val id = clipID.uuidString.lowercase()
        fun stored(labels: String): RemoteSource = Json.decodeFromString(
            RemoteSource.serializer(),
            """{"source":{"id":"x","frame_count":30,"sha256":"d"},"clips":[{"id":"$id",""" +
                """"start_frame":10,"end_frame":20,"labels":$labels}]}""",
        )
        assertEquals(listOf(clipID), source().clipsNotHeld(stored("[]")).map { it.clipID })
        assertEquals(
            emptyList<ClipContribution>(),
            source().clipsNotHeld(stored("""[{"name":" Gainer ","origin":"typed"}]""")),
        )
        assertEquals(1, source().clipsNotHeld(stored("""[{"name":"cork","origin":"typed"}]""")).size)
    }

    @Test
    fun aPoseTheFarmAlreadyHoldsIsNotUploadedAgain() = runBlocking {
        val farm = ScriptedFarm(
            listOf(
                registration(blobPresent = true),
                ScriptedFarm.Reply(status = 200, body = """{"clips":[]}"""),
                readBack,
            ),
        )
        val uploader = ContributionUploader(client = farm.client, credentials = FarmCredentials(MemorySecrets()))
        uploader.contribute(source(), session = "tok")
        assertFalse(farm.requests.any { it.method == "PUT" })
    }

    /** A key minted for a video someone else already contributed owns nothing, so it isn't kept. */
    @Test
    fun aClaimedVideoDropsTheKeyJustMinted() = runBlocking {
        val farm = ScriptedFarm(
            listOf(ScriptedFarm.Reply(409, """{"error":{"code":"SOURCE_ALREADY_CLAIMED","message":"m"}}""")),
        )
        val credentials = FarmCredentials(MemorySecrets())
        val uploader = ContributionUploader(client = farm.client, credentials = credentials)
        val error = caught("expected a claim conflict") { uploader.contribute(source(), session = "tok") }
        assertEquals(FarmError.SourceAlreadyClaimed, error)
        assertNull(credentials.sourceKey(videoID))
    }

    /**
     * A retry finds the key an interrupted try kept. A claim conflict proves it owns nothing all the same, so it goes.
     */
    @Test
    fun aClaimedVideoDropsTheKeyKeptFromAnEarlierTry() = runBlocking {
        val farm = ScriptedFarm(emptyList())
        val credentials = FarmCredentials(MemorySecrets())
        val uploader = ContributionUploader(client = farm.client, credentials = credentials)
        runCatching { uploader.contribute(source(), session = "tok") }
        assertNotNull(credentials.sourceKey(videoID))

        farm.script(listOf(ScriptedFarm.Reply(409, """{"error":{"code":"SOURCE_ALREADY_CLAIMED","message":"m"}}""")))
        runCatching { uploader.contribute(source(), session = "tok") }

        assertNull(credentials.sourceKey(videoID))
    }

    // Consent

    @Test
    fun consentBelongsToTheUserWhoGaveIt() {
        val credentials = FarmCredentials(MemorySecrets())
        assertFalse(credentials.hasConsented)

        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        assertFalse(credentials.hasConsented)
        credentials.recordConsent()
        assertTrue(credentials.hasConsented)

        credentials.signedOut()
        assertTrue("signing out doesn't take it back", credentials.hasConsented)

        credentials.signedIn(sessionToken = "tok", userID = "user-2")
        assertFalse("another account hasn't seen the disclosure", credentials.hasConsented)

        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        assertTrue(credentials.hasConsented)
        credentials.withdrawConsent()
        assertFalse(credentials.hasConsented)
    }

    /**
     * An agreement counts only for the disclosure version it was given to: one given to older words, or stored before
     * versions were, is asked again.
     */
    @Test
    fun consentToAnOlderDisclosureIsAskedAgain() {
        val store = MemorySecrets()
        val credentials = FarmCredentials(store)
        credentials.signedIn(sessionToken = "tok", userID = "user-1")

        credentials.recordConsent(version = ContributionDisclosure.version - 1)
        assertFalse(credentials.hasConsented)
        assertTrue(credentials.hasConsented(version = ContributionDisclosure.version - 1))

        credentials.recordConsent()
        assertTrue(credentials.hasConsented)

        store.removeValue("consent-disclosure-version")
        assertFalse("an agreement stored before versions were", credentials.hasConsented)
    }

    /**
     * The farm's record of the agreement counts only for the agreement held here: a new agreement, a withdrawal or a
     * new disclosure version needs it sent again.
     */
    @Test
    fun theFarmsRecordFollowsTheAgreementHere() {
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        credentials.recordConsent()
        assertFalse(credentials.farmHasRecordedConsent)

        credentials.farmRecordedConsent()
        assertTrue(credentials.farmHasRecordedConsent)

        credentials.recordConsent()
        assertFalse("a new agreement goes to the farm again", credentials.farmHasRecordedConsent)

        credentials.farmRecordedConsent(version = ContributionDisclosure.version - 1)
        assertFalse("the farm recorded an older version", credentials.farmHasRecordedConsent)

        credentials.farmRecordedConsent()
        credentials.withdrawConsent()
        assertFalse(credentials.farmHasRecordedConsent)
    }

    /**
     * The next account on this phone hasn't seen the disclosure, even signing in as the same Google user: the account
     * that agreed is gone.
     */
    @Test
    fun deletingTheAccountWithdrawsConsent() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 204, body = "")))
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        credentials.recordConsent()

        FarmAccount(client = farm.client, credentials = credentials).deleteAccount()

        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        assertFalse(credentials.hasConsented)
    }

    /**
     * With no key held here, the account call is the only one that reaches the contributions, so its `401` must not
     * read as a finished deletion.
     */
    @Test
    fun anExpiredSessionOnTheAccountCallIsNotADeletion() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 401, body = "")))
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        val account = FarmAccount(client = farm.client, credentials = credentials)

        val error = caught("a 401 on DELETE /api/account reported success") { account.deleteAccount() }
        assertEquals(AccountDeletionError.SignInExpired, error)

        assertEquals(listOf("DELETE /api/account"), farm.calls)
        assertFalse("the dead session is kept, so a retry can only 401 again", account.isSignedIn)
        assertNull(credentials.sessionToken)
    }

    /**
     * A `401` on a source stops before the account call, keeps that source's key for the retry, and ends the session
     * the same way the account call's `401` does.
     */
    @Test
    fun anExpiredSessionOnASourceStopsTheDeletion() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 401, body = "")))
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        val key = credentials.sourceKeyMintingIfNeeded(videoID)
        val account = FarmAccount(client = farm.client, credentials = credentials)

        val error = caught("a 401 on DELETE /api/sources reported success") { account.deleteAccount() }
        assertEquals(AccountDeletionError.SignInExpired, error)

        assertEquals(listOf("DELETE /api/sources/$videoID"), farm.calls)
        assertEquals(key, credentials.sourceKey(videoID))
        assertFalse(account.isSignedIn)
        assertNull(credentials.sessionToken)
    }

    @Test
    fun givesUpWaitingForIngestWithBlobMissing() = runBlocking {
        val farm = ScriptedFarm(
            listOf(
                registration(blobPresent = false),
                ScriptedFarm.Reply(status = 200, body = ""),
                registration(blobPresent = false),
                registration(blobPresent = false),
            ),
        )
        val uploader = ContributionUploader(client = farm.client, credentials = FarmCredentials(MemorySecrets()))
        uploader.ingestPollDelays = listOf(0.0, 0.0)
        uploader.sleep = { }
        val error = caught("expected the wait to give up") { uploader.contribute(source(), session = "tok") }
        assertEquals(FarmError.BlobMissing, error)
    }

    // Android additions

    /** The build's farm endpoint: an https URL with a host, or no farm at all. */
    @Test
    fun theEndpointMustBeAnHttpsURLWithAHost() {
        val endpoint = FarmConfiguration.parseEndpoint(" https://farm.example.com ")
        assertEquals("https://farm.example.com", endpoint.toString())
        assertEquals("HTTPS://farm.test/", FarmConfiguration.parseEndpoint("HTTPS://farm.test/").toString())
        assertNull(FarmConfiguration.parseEndpoint(null))
        assertNull(FarmConfiguration.parseEndpoint(""))
        assertNull(FarmConfiguration.parseEndpoint("   "))
        assertNull(FarmConfiguration.parseEndpoint("http://farm.test"))
        assertNull(FarmConfiguration.parseEndpoint("https://"))
        assertNull(FarmConfiguration.parseEndpoint("farm.test"))
    }

    /** A base URL with a path or a trailing slash still reaches the farm's routes under it. */
    @Test
    fun routesJoinTheBaseURLWithOneSlash() = runBlocking {
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(status = 204, body = "")))
        val client = FarmClient(baseURL = java.net.URI("https://farm.test/v1/"), transport = farm.client.transport)
        client.deleteAccount(session = "tok")
        assertEquals("https://farm.test/v1/api/account?contributions=delete", farm.requests.single().url.toString())
    }
}
