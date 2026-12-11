package com.hoiekim.turnip.camera

import com.hoiekim.turnip.settings.AnalysisMode
import com.hoiekim.turnip.settings.TurnipSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * The pre-recording gate (#205): Record must refuse, not crash, when the recorder has no video connection — the
 * state on any device where the output could not be attached (including a JVM test, which is also the first thing a
 * new contributor runs).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CameraCaptureViewModelTests {
    private val viewModels = mutableListOf<CameraCaptureViewModel>()

    @Before
    fun setUp() {
        // `@MainActor`: the view model and its CameraX session run on the main dispatcher.
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        viewModels.forEach { it.close() }
        Dispatchers.resetMain()
    }

    @Test
    fun testToggleRecordingRefusesWithoutAConfiguredSession() {
        // No `start()` call: the session was never configured and the recorder has no connection. Before the guard
        // this reached `startRecording` (on iOS, an uncatchable NSInvalidArgumentException).
        val viewModel = makeViewModel { TurnipSettings(analysisMode = AnalysisMode.offline) }
        assertFalse(viewModel.hasCaptureDevice)

        viewModel.toggleRecording()

        assertFalse(viewModel.isRecording)
    }

    @Test
    fun testToggleRecordingRefusesInRealTimeModeToo() {
        // Real-time mode arms the live-pose tap first; the arm guards on the same missing connections, so the refusal
        // must hold there too.
        val viewModel = makeViewModel { TurnipSettings(analysisMode = AnalysisMode.realTime) }

        viewModel.toggleRecording()

        assertFalse(viewModel.isRecording)
    }

    @Test
    fun testHasCaptureDeviceStartsFalse() {
        // The record button gates on this flag, so it must start in the not-ready state and only flip once
        // configuration completes.
        val viewModel = makeViewModel { TurnipSettings() }
        assertFalse(viewModel.hasCaptureDevice)
        assertFalse(viewModel.isFinishingRecording)
    }

    /** `CameraCaptureViewModel(settingsProvider:)`: everything else is the production default, never started. */
    private fun makeViewModel(settingsProvider: () -> TurnipSettings): CameraCaptureViewModel =
        CameraCaptureViewModel(settingsProvider = settingsProvider).also { viewModels.add(it) }
}
