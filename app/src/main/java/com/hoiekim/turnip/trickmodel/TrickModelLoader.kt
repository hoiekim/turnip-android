package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.modelupdates.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Loads the trick model the OTA update staged, once per launch, for every analysis to share.
 *
 * Once, so a session never switches models partway: an update staged after the load waits for the next launch, and
 * the loaded model is kept, never reloaded from the store, whose files the next update may replace.
 *
 * A model staged since the last load is tried first. If it loads, the store makes it the active model and lets the one
 * before it go; if it doesn't, the store deletes it and the active model, kept for exactly this, loads instead
 * (`MODEL_CONTRACT.md` §4). [model] returns `null` when nothing is staged or nothing staged loads. Analysis then
 * proposes clips with the heuristic `TrickWindowDetector`, so the app is never without a proposal path.
 */
class TrickModelLoader(private val store: ModelUpdateStore?) {
    private val mutex = Mutex()
    private var loading: Deferred<TrickModel?>? = null

    /** The loaded model, loading it on the first call; later and overlapping calls share that first load, failed or not. */
    suspend fun model(): TrickModel? {
        val task = mutex.withLock {
            loading ?: AppEnvironment.appScope.async(Dispatchers.IO) { load(store) }.also { loading = it }
        }
        return task.await()
    }

    companion object {
        val shared: TrickModelLoader by lazy { TrickModelLoader(ModelUpdateStore.production) }

        private val logger = TurnipLog("TrickModel")

        private suspend fun load(store: ModelUpdateStore?): TrickModel? {
            if (store == null) return null
            store.pendingModel()?.let { pending ->
                val model = load(pending)
                if (model != null) {
                    store.markLoaded(pending.version)
                    return model
                }
                store.discard(pending.version)
            }
            val active = store.activeModel() ?: return null
            return load(active)
        }

        private suspend fun load(staged: ModelUpdateStore.StagedModel): TrickModel? {
            val version = staged.version.rawValue
            return try {
                TrickModel.load(staged.artifactURL, version).also { logger.notice("Loaded trick model $version") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("Trick model $version didn't load: $e")
                null
            }
        }
    }
}
