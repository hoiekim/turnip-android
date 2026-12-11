package com.hoiekim.turnip.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

// UI contract (wave 2): the home-ui part replaces these with the real composables, same signatures.

@Composable
fun HomeView(
    viewModel: VideoLibraryViewModel,
    openCamera: () -> Unit,
    openSettings: () -> Unit,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")

@Composable
fun HomeHeader(modifier: Modifier = Modifier): Unit = TODO("stub")

@Composable
fun HomeSettingsButton(action: () -> Unit, modifier: Modifier = Modifier): Unit = TODO("stub")

@Composable
fun SettingsToolbarButton(action: () -> Unit, modifier: Modifier = Modifier): Unit = TODO("stub")

object GalleryFilterButton {
    enum class Placement { toolbar, overlay, rootControls }
}

@Composable
fun GalleryFilterButton(
    viewModel: VideoLibraryViewModel,
    placement: GalleryFilterButton.Placement,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")

/** The `WordmarkNavigationBar` view modifier: the root pages' transparent wordmark bar over [content]. */
@Composable
fun WordmarkNavigationBar(
    isScrolled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
): Unit = TODO("stub")

/** The `HomeNavigationBar` view modifier: [WordmarkNavigationBar] plus Home's filter and settings controls. */
@Composable
fun HomeNavigationBar(
    viewModel: VideoLibraryViewModel,
    showSettings: () -> Unit,
    isScrolled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
): Unit = TODO("stub")

@Composable
fun PhotosAccessDeniedView(restricted: Boolean, modifier: Modifier = Modifier): Unit = TODO("stub")

@Composable
fun ResolutionProgressContent(
    resolution: VideoLibraryViewModel.Resolution?,
    cancel: (() -> Unit)?,
    cancelIdentifier: String? = null,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")
