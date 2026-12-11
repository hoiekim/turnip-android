package com.hoiekim.turnip.modelupdates

import com.hoiekim.turnip.BuildConfig
import com.hoiekim.turnip.foundation.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Wires the OTA model-update service into the app lifecycle.
 *
 * The endpoint is configured (`TURNIP_MODEL_UPDATE_ENDPOINT` names the farm), so the poll runs on launch and on every
 * foreground: the app calls [checkForUpdates] from both. When the value is blank or not https,
 * [ModelUpdateConfiguration.endpoint] is `null` and `checkForUpdates` becomes a no-op with zero network traffic.
 */
object ModelUpdateLifecycle {
    /**
     * One service for the process lifetime. [ModelUpdateService] suppresses overlapping checks with an in-flight
     * guard, which only works when every foreground firing goes through the same instance — a fresh service per call
     * would make the guard dead code. `null` when there is no Application Support directory yet: nothing to do.
     */
    private val service: ModelUpdateService<HttpModelUpdateClient>? by lazy {
        ModelUpdateStore.production?.let {
            ModelUpdateService(
                baseURL = ModelUpdateConfiguration.endpoint,
                client = HttpModelUpdateClient(),
                store = it,
                clientVersion = BuildConfig.VERSION_NAME,
            )
        }
    }

    /**
     * Runs one update check: fetch the manifest, and stage a different trick-detection model for `TrickModelLoader`,
     * which loads once per launch. The running session never hot-swaps models.
     *
     * Concurrent firings are coalesced: a check that starts while another is in flight is dropped by the service — the
     * in-flight check covers it.
     *
     * Returns at once and is safe to call from the main thread: the check runs in the app scope on the IO dispatcher,
     * so the manifest fetch, hashing, and atomic stage structurally cannot run on the main thread, whatever the call
     * site.
     */
    fun checkForUpdates() {
        AppEnvironment.appScope.launch(Dispatchers.IO) {
            service?.checkForUpdates()
        }
    }
}
