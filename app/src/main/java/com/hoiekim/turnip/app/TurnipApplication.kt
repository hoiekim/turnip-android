package com.hoiekim.turnip.app

import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.hoiekim.turnip.contribution.ContributionOutbox
import com.hoiekim.turnip.contribution.ContributionRegion
import com.hoiekim.turnip.contribution.FarmAccount
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.drafts.DraftStore
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.home.PhotoVideoResolver
import com.hoiekim.turnip.modelupdates.ModelUpdateLifecycle
import com.hoiekim.turnip.personalization.PersonalLayer
import com.hoiekim.turnip.personalization.PersonalRebuildTask
import com.hoiekim.turnip.settings.TurnipSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant

/** Process start, the counterpart of `TurnipApp.init()`, and the app's foreground hooks. */
class TurnipApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppEnvironment.install(this)
        PersonalRebuildTask.register()
        // The sweep races in-flight resolutions: this session can export a fresh composition while the sweep below is
        // still listing the temporary directory. The launch time captured here bounds what the sweep may delete, so
        // only files orphaned by previous sessions are swept and anything written after launch is never touched. See
        // `PhotoVideoResolver.deleteOrphanedTemporaryExports`.
        val launchDate = Instant.now()
        AppEnvironment.appScope.launch(Dispatchers.IO) {
            PhotoVideoResolver.deleteOrphanedTemporaryExports(launchDate)
            PhotoVideoResolver.deleteOrphanedTemporaryRecordings(launchDate)
            PhotoVideoResolver.deleteOrphanedTemporaryPoseStores(launchDate)
        }
        // Debug builds warm up the screenshot harnesses' sample movies here, before any screen appears, when a UI test
        // names one (`-screenshotClipEditor`, `-screenshotClipEditorFollow`, …): ported with the harnesses.

        // iOS's `didBecomeActiveNotification`: the app's first start and every return to the foreground.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) didBecomeActive()
            },
        )
    }

    private fun didBecomeActive() {
        val scope = ProcessLifecycleOwner.get().lifecycleScope
        // The OTA model-update poll. `checkForUpdates` runs itself on the IO dispatcher, so the manifest fetch,
        // hashing, and atomic stage stay off the main thread.
        ModelUpdateLifecycle.checkForUpdates()
        scope.launch { FarmAccount.shared.verifyCredential() }
        scope.launch { ContributionRegion.turnOffContributingIfUnavailable(settings = TurnipSettingsStore.shared) }
        ContributionOutbox.shared.resume()
        // Drafts are kept a day (`DraftStore`), with nothing running in the background to delete them on time: one
        // past its day goes as the app comes back.
        DraftStore.shared.purgeExpired()
        scope.launch { PersonalLayer.shared.start() }
        // The farm's trick names, so the Profile groups by the newest, and the user's synonyms still waiting to go to
        // it (`docs/PROFILE_DESIGN.md` §4.2, §4.5).
        scope.launch {
            VocabularyStore.shared.refreshIfStale()
            VocabularyStore.shared.sendSynonyms(
                account = FarmAccount.shared,
                contributes = TurnipSettingsStore.shared.contributesClips,
            )
        }
    }
}
