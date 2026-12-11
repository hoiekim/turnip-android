package com.hoiekim.turnip.home

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.TurnipTheme

/** "Preparing video…": what every progress surface says before a resolve reports a download, and through an export. */
val VideoLibraryViewModel.Resolution.Companion.preparingTitle: String get() = "Preparing video…"

/**
 * The phase a resolve is in, as every progress surface words it: a download once the library reports a fraction,
 * "preparing" before that and through the composition export.
 */
val VideoLibraryViewModel.Resolution.statusTitle: String
    get() = if (downloadProgress == null) {
        VideoLibraryViewModel.Resolution.preparingTitle
    } else {
        "Downloading from the cloud…"
    }

/**
 * The white-on-dark progress stack shown over a poster while a video resolves — Home's first video
 * (`ResolvingDestination`) and Processing's browse to a neighbor (`ProcessingView`'s browsing overlay) are the same
 * situation, so they report it the same way: a real bar for a download, an indeterminate spinner otherwise. Callers
 * supply the background (through [modifier], ahead of this view's own padding), since one is a box over the poster
 * and the other a full-screen dim.
 *
 * [resolution] is `null` before the resolve has reported anything — read as "preparing". A `null` [cancel] hides the
 * Cancel button. [cancelIdentifier] is the Cancel button's test tag, for screens a UI test drives; `null` leaves it
 * unset, so two mounted surfaces never expose the same identifier.
 */
// The signature is the wave-2 UI contract's, which Processing calls too: [cancelIdentifier] stays ahead of [modifier].
@SuppressLint("ModifierParameter")
@Composable
fun ResolutionProgressContent(
    resolution: VideoLibraryViewModel.Resolution?,
    cancel: (() -> Unit)?,
    cancelIdentifier: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = resolution?.statusTitle ?: VideoLibraryViewModel.Resolution.preparingTitle,
            style = TurnipTheme.typography.subheadline,
            color = Color.White,
        )
        val progress = resolution?.downloadProgress
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress.toFloat() },
                modifier = Modifier.fillMaxWidth(),
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.3f),
            )
        } else {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        }
        if (cancel != null) {
            TextButton(
                onClick = cancel,
                modifier = if (cancelIdentifier != null) Modifier.testTag(cancelIdentifier) else Modifier,
                colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
            ) {
                Text("Cancel")
            }
        }
    }
}
