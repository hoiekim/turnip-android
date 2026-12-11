package com.hoiekim.turnip.camera

import com.hoiekim.turnip.camera.CaptureAuthorizationStatus.authorized
import com.hoiekim.turnip.camera.CaptureAuthorizationStatus.denied
import com.hoiekim.turnip.camera.CaptureAuthorizationStatus.notDetermined
import com.hoiekim.turnip.camera.CaptureAuthorizationStatus.restricted
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraAccessStateTests {
    @Test
    fun testAuthorizedVideoRow() {
        assertEquals(CameraAccessState.Authorized, CameraAccessState(video = authorized, audio = authorized))
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = authorized, audio = restricted),
        )
        assertEquals(
            CameraAccessState.NotDetermined,
            CameraAccessState(video = authorized, audio = notDetermined),
        )
        assertEquals(
            CameraAccessState.Denied(restricted = false),
            CameraAccessState(video = authorized, audio = denied),
        )
    }

    @Test
    fun testRestrictedVideoRow() {
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = restricted, audio = authorized),
        )
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = restricted, audio = restricted),
        )
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = restricted, audio = notDetermined),
        )
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = restricted, audio = denied),
        )
    }

    @Test
    fun testNotDeterminedVideoRow() {
        assertEquals(
            CameraAccessState.NotDetermined,
            CameraAccessState(video = notDetermined, audio = authorized),
        )
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = notDetermined, audio = restricted),
        )
        assertEquals(
            CameraAccessState.NotDetermined,
            CameraAccessState(video = notDetermined, audio = notDetermined),
        )
        assertEquals(
            CameraAccessState.NotDetermined,
            CameraAccessState(video = notDetermined, audio = denied),
        )
    }

    @Test
    fun testDeniedVideoRow() {
        assertEquals(
            CameraAccessState.Denied(restricted = false),
            CameraAccessState(video = denied, audio = authorized),
        )
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = denied, audio = restricted),
        )
        assertEquals(
            CameraAccessState.NotDetermined,
            CameraAccessState(video = denied, audio = notDetermined),
        )
        assertEquals(
            CameraAccessState.Denied(restricted = false),
            CameraAccessState(video = denied, audio = denied),
        )
    }

    @Test
    fun testRestrictedWinsOverNotDetermined() {
        // Branch order is load-bearing: a restricted side resolves to the linkless denied screen even when the other
        // side was never prompted. Swapping the restricted and notDetermined arms would silently change what that
        // user sees, so pin the order here.
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = notDetermined, audio = restricted),
        )
        assertEquals(
            CameraAccessState.Denied(restricted = true),
            CameraAccessState(video = restricted, audio = notDetermined),
        )
    }
}
