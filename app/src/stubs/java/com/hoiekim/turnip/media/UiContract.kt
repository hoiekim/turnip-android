package com.hoiekim.turnip.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.media3.exoplayer.ExoPlayer

// UI contract (wave 2): the processing-ui part replaces this with the real composable, same signature.

@Composable
fun VideoScrubBar(
    player: ExoPlayer,
    onScrubbingChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")
