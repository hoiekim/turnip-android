package com.hoiekim.turnip.contribution

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hoiekim.turnip.cliplist.ClipListItem

// UI contract (wave 2): the shell-ui part replaces these with the real composables, same signatures.

@Composable
fun ContributionSheet(
    plan: ContributionPlan,
    account: FarmAccount,
    invites: Boolean,
    thumbnail: suspend (ClipListItem) -> Bitmap?,
    confirm: (SourceContribution) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")

/** A section of [com.hoiekim.turnip.settings.SettingsView]'s list; `@Binding var contributesClips` → value + lambda. */
@Composable
fun FarmAccountSection(
    account: FarmAccount,
    outbox: ContributionOutbox,
    contributesClips: Boolean,
    onContributesClipsChange: (Boolean) -> Unit,
    availability: ContributionRegion.Availability,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")
