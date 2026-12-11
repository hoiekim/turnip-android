package com.hoiekim.turnip.processing

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hoiekim.turnip.home.VideoLibraryViewModel
import com.hoiekim.turnip.media.SelectedVideo

// UI contract (wave 2): the processing-ui part replaces this with the real composable, same signature.

@Composable
fun ProcessingView(
    video: SelectedVideo,
    runner: ProcessingRunning = ProcessingPipeline(),
    autostart: Boolean = true,
    popToRoot: () -> Unit = {},
    initialPoster: Bitmap? = null,
    poster: PosterLoader? = null,
    previous: BrowseNeighbor? = null,
    next: BrowseNeighbor? = null,
    browsingNeighbor: VideoLibraryViewModel.Resolution? = null,
    cancelBrowsing: (() -> Unit)? = null,
    trash: VideoTrash? = null,
    onRequestClose: (() -> Unit)? = null,
    dismissGestureHooks: ProcessingView.DismissGestureHooks? = null,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
    destination: @Composable (ProcessingResult, ProcessingDestinationActions) -> Unit,
): Unit = TODO("stub")
