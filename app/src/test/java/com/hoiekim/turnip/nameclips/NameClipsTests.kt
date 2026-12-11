package com.hoiekim.turnip.nameclips

import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.cliplist.ClipListViewModel
import com.hoiekim.turnip.cliplist.ClipSaveError
import com.hoiekim.turnip.cliplist.OfferContributing
import com.hoiekim.turnip.cliplist.SaveClipsOutcome
import com.hoiekim.turnip.cliplist.UnreadableClipAsset
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.ContributionInvitation
import com.hoiekim.turnip.contribution.ContributionOutbox
import com.hoiekim.turnip.contribution.ContributionOutboxStore
import com.hoiekim.turnip.contribution.ContributionPlan
import com.hoiekim.turnip.contribution.ContributionRegion
import com.hoiekim.turnip.contribution.FarmAccount
import com.hoiekim.turnip.contribution.FarmClient
import com.hoiekim.turnip.contribution.FarmCredentials
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.MemorySecrets
import com.hoiekim.turnip.contribution.ScriptedFarm
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.contribution.VideoIdentity
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.contribution.agreeAndRecordOnFarm
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.HttpResponse
import com.hoiekim.turnip.foundation.HttpTransport
import com.hoiekim.turnip.foundation.InMemoryKeyValueStore
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.settings.TurnipSettingsStore
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URI
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class NameClipsTests {
    private val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun item(start: TimeInterval, person: Int? = null, names: List<ClipName> = emptyList()): ClipListItem =
        ClipListItem(
            window = TrickWindow(startTime = start, endTime = start + 1),
            cropRect = fullFrame,
            personID = person,
            names = names,
            isAutoDetected = true,
        )

    private fun viewModel(
        items: List<ClipListItem>,
        poseFrames: List<PoseFrameResult> = emptyList(),
        contributes: Boolean = false,
        exportFails: Boolean = false,
        offerContributing: OfferContributing = { false },
    ): ClipListViewModel = ClipListViewModel(
        items = items,
        poseFrames = poseFrames,
        asset = File("/dev/null").toURI(),
        assetIdentifier = "asset-1",
        duration = 10.0,
        assetReader = UnreadableClipAsset,
        exportClip = { _, _, _, _ ->
            if (exportFails) throw ClipSaveError.ExportFailed(reason = "test")
            File("/tmp/fake.mp4")
        },
        saveToPhotos = { url, _ -> url.name },
        recordSaved = { emptyList() },
        offerContributing = offerContributing,
        makeDirectory = { File(System.getProperty("java.io.tmpdir"), "turnip-test-${UUID.randomUUID().uuidString}") },
        settingsProvider = { TurnipSettings(contributesClips = contributes) },
        announce = { },
        announceAfterScreenChange = { },
    )

    private fun names(model: ClipListViewModel, index: Int): List<ClipName> = model.clipsToName[index].names

    @Test
    fun namesAreTrimmedAndKeptOncePerClipInAnyCase() {
        val model = viewModel(listOf(item(1.0)))
        val id = model.clipsToName[0].id
        model.addName("  Gainer ", LabelOrigin.typed, id)
        model.addName("gainer", LabelOrigin.vocabulary, id)
        model.addName("   ", LabelOrigin.typed, id)
        model.addName("cork", LabelOrigin.vocabulary, id)
        assertEquals(
            listOf(ClipName(name = "Gainer", origin = LabelOrigin.typed), ClipName("cork", LabelOrigin.vocabulary)),
            names(model, 0),
        )
    }

    /** "Did you mean" puts the vocabulary's spelling where the typed name was, as a pick. */
    @Test
    fun aCorrectionReplacesTheTypedNameInPlace() {
        val typed = ClipName(name = "gainr", origin = LabelOrigin.typed)
        val model = viewModel(listOf(item(1.0, names = listOf(ClipName("hook", LabelOrigin.typed), typed))))
        model.replaceName(typed, "gainer", model.clipsToName[0].id)
        assertEquals(
            listOf(ClipName("hook", LabelOrigin.typed), ClipName("gainer", LabelOrigin.vocabulary)),
            names(model, 0),
        )
    }

    /**
     * The first clip's choice carries to the person's later clips that still read as it did; a clip already set
     * apart, and another person's clips, keep theirs.
     */
    @Test
    fun whoIsInItCarriesFromAPersonsFirstClip() {
        val model = viewModel(
            listOf(item(1.0, person = 1), item(3.0, person = 1), item(5.0, person = 1), item(7.0, person = 2)),
        )
        val clips = model.clipsToName
        model.setIsMe(false, clips[1].id)
        assertEquals(listOf(true, false, true, true), model.clipsToName.map { it.isMe })

        model.setIsMe(false, clips[0].id)
        assertEquals(listOf(false, false, false, true), model.clipsToName.map { it.isMe })
    }

    @Test
    fun namesUsedOnTheVideoComeOnceInTheOrderGiven() {
        val model = viewModel(
            listOf(
                item(1.0, names = listOf(ClipName("cork", LabelOrigin.typed), ClipName("hook", LabelOrigin.typed))),
                item(3.0, names = listOf(ClipName("Cork", LabelOrigin.typed), ClipName("gainer", LabelOrigin.typed))),
            ),
        )
        assertEquals(listOf("cork", "hook", "gainer"), model.namesUsedOnVideo)
    }

    /** An editor commit keeps the names; a retrim makes the window the user's, not detection's. */
    @Test
    fun editorCommitsKeepNamesAndARetrimClearsAutoDetected() {
        val model = viewModel(listOf(item(1.0, names = listOf(ClipName("cork", LabelOrigin.typed)))))
        val clip = model.clipsToName[0]
        val unchanged = ClipEditorResult(window = clip.window, cropRect = clip.cropRect, followCrop = clip.followCrop)
        model.applyEditorResult(unchanged, clip.id)
        assertTrue(model.clipsToName[0].isAutoDetected)
        assertEquals(listOf(ClipName("cork", LabelOrigin.typed)), names(model, 0))

        val retrimmed = ClipEditorResult(
            window = TrickWindow(startTime = 1.2, endTime = 2.0),
            cropRect = clip.cropRect,
            followCrop = clip.followCrop,
        )
        model.applyEditorResult(retrimmed, clip.id)
        assertFalse(model.clipsToName[0].isAutoDetected)
        assertEquals(listOf(ClipName("cork", LabelOrigin.typed)), names(model, 0))
    }

    // Contribution plan

    /**
     * With Contribute named clips on, only saved, named clips go; the sequence is the person's of the first clip
     * marked as the user, and another person's clip stays behind.
     */
    @Test
    fun planSendsTheFirstPersonsSavedNamedClips() = runTest {
        val named = listOf(ClipName("cork", LabelOrigin.typed))
        val first = item(1.0, person = 1, names = named)
        val second = item(4.0, person = 2, names = named)
        val unnamed = item(6.0, person = 1)
        val model = viewModel(listOf(first, second, unnamed), poseFrames = posed(0.0, 10.0), contributes = true)
        model.save()

        val plan = model.contributionPlan()
        assertEquals(listOf(first.id, second.id), plan.clips.map { it.first.id })
        assertEquals(
            listOf(ContributionPlan.ClipStatus.ready, ContributionPlan.ClipStatus.otherPerson),
            plan.clips.map { it.second },
        )
        assertEquals(listOf(first.id), plan.source?.clips?.map { it.clipID })
        assertEquals(VideoIdentity.videoID("asset-1"), plan.source?.videoID)
    }

    /**
     * Contribute named clips off, or a video with no pose analysis ("Clip it"): nothing to contribute, so the sheet
     * never opens.
     */
    @Test
    fun planIsEmptyWhileTheSettingIsOffOrTheVideoHasNoPose() = runTest {
        val named = listOf(ClipName("cork", LabelOrigin.typed))
        val off = viewModel(listOf(item(1.0, names = named)), poseFrames = posed(0.0, 10.0))
        off.save()
        assertFalse(off.contributionPlan().hasClips)

        val unposed = viewModel(listOf(item(1.0, names = named)), contributes = true)
        unposed.save()
        assertFalse(unposed.contributionPlan().hasClips)
    }

    @Test
    fun planRefusesAVideoPoseTrackingMostlyLost() = runTest {
        val clip = item(1.0, names = listOf(ClipName("cork", LabelOrigin.typed)))
        // Pose only at the very start and end: the window from 1 s to 2 s is all gaps.
        val model = viewModel(listOf(clip), poseFrames = posed(0.0, 0.3) + posed(9.0, 10.0), contributes = true)
        model.save()

        val plan = model.contributionPlan()
        assertEquals(ContributionPlan.Quality.unusable, plan.quality)
        assertNull(plan.source)
    }

    // Save Clips

    /**
     * A farm this build can reach, with an account that hasn't agreed to contribute; `null` for a build with no farm.
     */
    private fun makeAccount(farm: ScriptedFarm?): FarmAccount =
        FarmAccount(client = farm?.client, credentials = FarmCredentials(store = MemorySecrets()))

    /**
     * An outbox over its own directory and settings, with Contribute named clips set to [contributes]: off, it clears
     * whatever is queued.
     */
    private fun makeOutbox(account: FarmAccount, contributes: Boolean = false): ContributionOutbox {
        val directory = File(
            System.getProperty("java.io.tmpdir"),
            "turnip-name-clips-outbox-${UUID.randomUUID().uuidString}",
        )
        val settings = TurnipSettingsStore(defaults = InMemoryKeyValueStore())
        settings.contributesClips = contributes
        return ContributionOutbox(
            account = account,
            settings = settings,
            store = ContributionOutboxStore(directory = directory),
            savedClip = { null },
            vocabulary = { TrickVocabulary.seed },
        )
    }

    private suspend fun saveOutcome(model: ClipListViewModel, farm: ScriptedFarm?): String {
        val account = makeAccount(farm)
        return when (model.saveClips(account, makeOutbox(account))) {
            SaveClipsOutcome.Failed -> "failed"
            SaveClipsOutcome.Finished -> "finished"
            is SaveClipsOutcome.AsksToContribute -> "asks"
            is SaveClipsOutcome.InvitesToContribute -> "invites"
        }
    }

    /**
     * Clip List's and Name Clips' Save Clips: a clip that fails keeps the screen up, whatever the farm would have
     * asked.
     */
    @Test
    fun saveClipsStaysUpWhenAClipFails() = runTest {
        val model = viewModel(
            listOf(item(1.0, names = cork)),
            poseFrames = posed(0.0, 10.0),
            contributes = true,
            exportFails = true,
        )
        val outcome = saveOutcome(model, ScriptedFarm(emptyList()))
        assertEquals("failed", outcome)
    }

    /** A saved, named clip of the user on an analyzed video asks an account that hasn't agreed, before Home. */
    @Test
    fun saveClipsAsksBeforeHomeUntilTheAccountHasAgreed() = runTest {
        val model = viewModel(listOf(item(1.0, names = cork)), poseFrames = posed(0.0, 10.0), contributes = true)
        val outcome = saveOutcome(model, ScriptedFarm(emptyList()))
        assertEquals("asks", outcome)
    }

    /**
     * Once the account has agreed, the save asks nothing: its named clips go to the outbox and the screen goes
     * straight to Home. No one is signed in, so nothing is sent from here.
     */
    @Test
    fun saveClipsQueuesTheClipsOnceTheAccountHasAgreed() = runTest {
        val model = viewModel(listOf(item(1.0, names = cork)), poseFrames = posed(0.0, 10.0), contributes = true)
        val credentials = FarmCredentials(store = MemorySecrets())
        credentials.signedIn(sessionToken = "tok", appleUserID = "user-1")
        credentials.agreeAndRecordOnFarm()
        credentials.signedOut()
        val account = FarmAccount(client = ScriptedFarm(emptyList()).client, credentials = credentials)
        val outbox = makeOutbox(account, contributes = true)

        val outcome = model.saveClips(account, outbox)
        if (outcome != SaveClipsOutcome.Finished) fail("an account that agreed was asked again")
        assertEquals("the agreed save's clip never reached the outbox", 1, outbox.waitingClipCount)
        outbox.cancelAll()
    }

    /**
     * With nothing to send — Contribute named clips off and contributing already offered, or no farm in this build —
     * the save goes straight to Home.
     */
    @Test
    fun saveClipsGoesHomeWithNothingToSend() = runTest {
        val off = viewModel(listOf(item(1.0, names = cork)), poseFrames = posed(0.0, 10.0))
        val offOutcome = saveOutcome(off, ScriptedFarm(emptyList()))
        assertEquals("finished", offOutcome)

        val noFarm = viewModel(listOf(item(1.0, names = cork)), poseFrames = posed(0.0, 10.0), contributes = true)
        val noFarmOutcome = saveOutcome(noFarm, null)
        assertEquals("finished", noFarmOutcome)
    }

    // Offering contributing

    /**
     * The whole flow with Contribute named clips off: a clip of the user, named, on an analyzed video, saved. That
     * save offers contributing with the clips it would send, before Home; the next save goes straight to Home.
     */
    @Test
    fun saveClipsOffersContributingOnceWithTheSwitchOff() = runTest {
        val settings = settingsSuite()
        val clip = item(1.0, person = 1, names = cork)
        val first = viewModel(listOf(clip), poseFrames = posed(0.0, 10.0), offerContributing = offer(settings))
        val account = makeAccount(ScriptedFarm(emptyList()))

        val outcome = first.saveClips(account, makeOutbox(account))

        if (outcome !is SaveClipsOutcome.InvitesToContribute) {
            fail("the save didn't offer contributing")
            return@runTest
        }
        assertEquals(listOf(clip.id), outcome.value.source?.clips?.map { it.clipID })
        assertTrue(settings.hasBeenOfferedContributing)
        val second = viewModel(
            listOf(item(1.0, names = cork)),
            poseFrames = posed(0.0, 10.0),
            offerContributing = offer(settings),
        )
        val secondOutcome = saveOutcome(second, ScriptedFarm(emptyList()))
        assertEquals("finished", secondOutcome)
    }

    /**
     * A save whose clips couldn't be sent goes straight to Home and keeps the offer for one that could: a clip with no
     * name, a video with no pose analysis ("Clip it"), one whose pose tracking was mostly lost, a clip of someone
     * else, a build with no farm.
     */
    @Test
    fun saveClipsKeepsTheOfferForClipsThatCouldBeSent() = runTest {
        val settings = settingsSuite()
        val offer = offer(settings)
        val posed = posed(0.0, 10.0)
        val someoneElse = viewModel(listOf(item(1.0, names = cork)), poseFrames = posed, offerContributing = offer)
        someoneElse.setIsMe(false, someoneElse.clipsToName[0].id)
        val saves: List<Pair<String, ClipListViewModel>> = listOf(
            "no name" to viewModel(listOf(item(1.0)), poseFrames = posed, offerContributing = offer),
            "no pose" to viewModel(listOf(item(1.0, names = cork)), offerContributing = offer),
            // Pose only at the very start and end: the clip from 1 s to 2 s is all gaps.
            "pose mostly lost" to viewModel(
                listOf(item(1.0, names = cork)),
                poseFrames = posed(0.0, 0.3) + posed(9.0, 10.0),
                offerContributing = offer,
            ),
            "someone else" to someoneElse,
        )
        val noFarm = viewModel(listOf(item(1.0, names = cork)), poseFrames = posed, offerContributing = offer)

        for ((label, model) in saves) {
            val outcome = saveOutcome(model, ScriptedFarm(emptyList()))
            assertEquals(label, "finished", outcome)
        }
        val noFarmOutcome = saveOutcome(noFarm, null)
        assertEquals("no farm", "finished", noFarmOutcome)
        assertFalse(settings.hasBeenOfferedContributing)
    }

    /**
     * The screen stays saving until the outcome is known: the offer is read after the clips are in the gallery, and a
     * tap or Back landing while it is would otherwise find the screen free.
     */
    @Test
    fun saveClipsStaysSavingWhileTheOfferIsRead() = runTest {
        var model: ClipListViewModel? = null
        var savingWhileOffered = false
        model = viewModel(
            listOf(item(1.0, names = cork)),
            poseFrames = posed(0.0, 10.0),
            offerContributing = {
                savingWhileOffered = model?.isSaving ?: false
                false
            },
        )
        val saving = model

        val outcome = saveOutcome(saving, ScriptedFarm(emptyList()))

        assertEquals("finished", outcome)
        assertTrue("the screen was free while the offer was read", savingWhileOffered)
        assertFalse(saving.isSaving)
    }

    /** An account that has agreed, and then turned the switch off, isn't offered it again. */
    @Test
    fun saveClipsDoesNotOfferContributingToAnAccountThatAgreed() = runTest {
        val settings = settingsSuite()
        val model = viewModel(
            listOf(item(1.0, names = cork)),
            poseFrames = posed(0.0, 10.0),
            offerContributing = offer(settings),
        )
        val credentials = FarmCredentials(store = MemorySecrets())
        credentials.signedIn(sessionToken = "tok", appleUserID = "user-1")
        credentials.agreeAndRecordOnFarm()
        val account = FarmAccount(client = ScriptedFarm(emptyList()).client, credentials = credentials)

        val outcome = model.saveClips(account, makeOutbox(account))

        if (outcome != SaveClipsOutcome.Finished) fail("an account that agreed was offered contributing")
        assertFalse(settings.hasBeenOfferedContributing)
    }

    // Card size

    /**
     * The card's side depends on the screen alone: the width less its insets, giving up height only where the naming
     * controls wouldn't fit below it, and never below a usable floor.
     */
    @Test
    fun cardSideIsTheWidthUnlessTheControlsWouldNotFit() {
        assertEquals(408.0, NameClipsLayout.cardSide(CGSize(440.0, 700.0)), 0.0)
        assertEquals(345.0, NameClipsLayout.cardSide(CGSize(393.0, 585.0)), 0.0)
        assertEquals(233.0, NameClipsLayout.cardSide(CGSize(375.0, 473.0)), 0.0)
        assertEquals(220.0, NameClipsLayout.cardSide(CGSize(320.0, 400.0)), 0.0)
    }

    /**
     * The card follows the page until it settles, bottom bar and all, but not the bar stepping aside for the keyboard
     * while typing, nor the bar coming back above a keyboard that is still leaving (Needs a name). Sizes measured on
     * an iPhone SE.
     */
    @Test
    fun cardFollowsThePageUnlessTyping() {
        val barless = CGSize(375.0, 576.5)
        val settled = CGSize(375.0, 502.5)
        val typing = CGSize(375.0, 593.0)
        assertTrue(NameClipsLayout.acceptsMeasurement(barless, CGSize.zero, isTyping = false))
        assertTrue(NameClipsLayout.acceptsMeasurement(settled, barless, isTyping = false))
        assertFalse(NameClipsLayout.acceptsMeasurement(typing, settled, isTyping = true))
        assertFalse(NameClipsLayout.acceptsMeasurement(CGSize(375.0, 242.5), settled, isTyping = true))
        assertTrue(NameClipsLayout.acceptsMeasurement(typing, CGSize.zero, isTyping = true))
        assertTrue(NameClipsLayout.acceptsMeasurement(CGSize(667.0, 300.0), settled, isTyping = true))
    }

    // Vocabulary

    @Test
    fun vocabularyResolvesSpellingsAndSuggestsCorrections() {
        val vocabulary = TrickVocabulary.seed
        assertEquals("cork", vocabulary.canonicalName(" CorkScrew "))
        assertNull(vocabulary.canonicalName("butterfly twist"))
        assertEquals(listOf("cork", "scoot"), vocabulary.names("co"))
        assertEquals(listOf("cartfull", "cork", "gainer", "hook", "scoot"), vocabulary.names(""))
        assertEquals("gainer", vocabulary.suggestedCorrection("gainr"))
        assertEquals("cork", vocabulary.suggestedCorrection("corkscrew"))
        assertNull(vocabulary.suggestedCorrection("cork"))
        assertNull("two edits from hook is too far for three letters", vocabulary.suggestedCorrection("bok"))
    }

    /** The newest vocabulary wins, and a fetched one survives a relaunch. */
    @Test
    fun vocabularyStoreAdoptsOnlyANewerFetchAndCachesIt() = runTest {
        val cache = File(System.getProperty("java.io.tmpdir"), "vocab-${UUID.randomUUID().uuidString}.json")
        try {
            val newer = """{"taxonomy_version":4,"vocabulary":[{"canonical":"btwist","aliases":["butterfly twist"]}]}"""
            val client = FarmClient(
                baseURL = URI("https://farm.test"),
                transport = HttpTransport { HttpResponse(statusCode = 200, body = newer.toByteArray()) },
            )
            val store = VocabularyStore(client = client, cacheURL = cache)
            assertEquals(TrickVocabulary.seed, store.current)
            store.refreshIfStale()
            assertEquals(4, store.current.taxonomyVersion)
            assertEquals(4, VocabularyStore(client = null, cacheURL = cache).current.taxonomyVersion)
        } finally {
            cache.delete()
        }
    }

    private companion object {
        val cork = listOf(ClipName("cork", LabelOrigin.typed))

        /** Frames every tenth of a second from [start] through [end], each a full, sure body: `stride(through:)`. */
        fun posed(start: TimeInterval, end: TimeInterval): List<PoseFrameResult> =
            generateSequence(0) { it + 1 }
                .map { index -> index to start + index * 0.1 }
                .takeWhile { (_, time) -> time <= end }
                .map { (index, time) ->
                    PoseFrameResult(
                        frameIndex = index,
                        timestamp = time,
                        keypoints = PoseKeypoint.names.map {
                            PoseKeypoint(name = it, y = 0.5f, x = 0.5f, confidence = 0.9f)
                        },
                    )
                }
                .toList()

        fun settingsSuite(): TurnipSettingsStore = TurnipSettingsStore(defaults = InMemoryKeyValueStore())

        /** The offer over [settings], on a storefront where contributing is offered. */
        fun offer(settings: TurnipSettingsStore): OfferContributing = {
            ContributionInvitation.offerOnce(
                settings = settings,
                availability = { ContributionRegion.Availability.available },
            )
        }
    }
}
