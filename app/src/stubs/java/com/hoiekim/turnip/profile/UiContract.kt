package com.hoiekim.turnip.profile

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hoiekim.turnip.app.ProfileScreenShape
import com.hoiekim.turnip.contribution.VocabularyStore

// UI contract (wave 2): the profile-ui part replaces this with the real composable, same signature.

@Composable
fun ProfileView(
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    path: List<ProfileRoute>,
    onPathChange: (List<ProfileRoute>) -> Unit,
    openSettings: () -> Unit,
    screenShape: ProfileScreenShape,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")
