package com.hoiekim.turnip.contribution

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.PrimaryActionBar
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight

/**
 * The contribution confirmation sheet (`docs/CONTRIBUTION_DESIGN.md` §3.3), shown until the account has agreed: the
 * saved, named clips Settings' Contribute named clips offers, with their names; what is sent and what never is; the
 * disclosure the farm requires; the 16-or-older confirmation; sign-in when there is no session; and Confirm, which
 * covers these clips and every later save. Not Now sends nothing and agrees to nothing — the clips are already saved.
 *
 * When it [invites], the one save that offers contributing with Contribute named clips off (`ContributionInvitation`),
 * it first asks "Help improve Turnip?". Continue goes on to the agreement, whose Confirm also turns the switch on
 * (`ContributionOutbox.confirm`); Not Now there leaves the switch off, and no save asks again.
 *
 * This is the sheet's content: the presenter shows it in a `ModalBottomSheet` (iOS's `.sheet`) and closes that in
 * [onDismiss], iOS's `dismiss()`.
 */
@Composable
fun ContributionSheet(
    plan: ContributionPlan,
    account: FarmAccount,
    invites: Boolean,
    thumbnail: suspend (ClipListItem) -> Bitmap?,
    confirm: (SourceContribution) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var signInFailure by remember { mutableStateOf<String?>(null) }
    var confirmsAge by remember { mutableStateOf(false) }
    // Whether Continue has taken the invitation on to the agreement.
    var hasContinued by remember { mutableStateOf(false) }
    val isInviting = invites && !hasContinued

    Column(
        modifier
            .fillMaxSize()
            .background(TurnipTheme.colors.secondarySystemBackground),
    ) {
        // The inline navigation bar: Not Now where iOS puts the cancellation action, the title centred.
        Box(
            Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp)
                    .testTag("contribution-dismiss"),
            ) {
                Text("Not Now", style = TurnipTheme.typography.body, color = TurnipTheme.colors.accent)
            }
            if (!isInviting) {
                Text(
                    "Contribute Clips",
                    style = TurnipTheme.typography.headline,
                    color = TurnipTheme.colors.primary,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .semantics { heading() },
                )
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (isInviting) {
                Invitation()
            } else {
                Agreement(
                    plan = plan,
                    account = account,
                    thumbnail = thumbnail,
                    confirmsAge = confirmsAge,
                    onConfirmsAgeChange = { confirmsAge = it },
                    onSignInFailure = { signInFailure = it },
                )
            }
        }
        if (isInviting) {
            PrimaryActionBar("Continue", modifier = Modifier.testTag("contribution-continue")) { hasContinued = true }
        } else {
            PrimaryActionBar(
                "Agree and Contribute",
                modifier = Modifier.testTag("contribution-confirm"),
                isEnabled = ContributionSheet.canConfirm(account.isSignedIn, plan, confirmsAge),
            ) {
                val source = plan.source
                if (confirmsAge && source != null) {
                    confirm(source)
                    onDismiss()
                }
            }
        }
    }
    ErrorAlert("Couldn't sign in", signInFailure) { signInFailure = it }
}

/**
 * The contribution sheet's static helpers, which its tests call; the composable is [ContributionSheet] above.
 */
object ContributionSheet {
    /**
     * Confirm needs a session, something to send, and the 16-or-older confirmation: the farm takes contributions only
     * from people who are 16 or older (`docs/CONTRIBUTION_DESIGN.md` §3.3).
     */
    fun canConfirm(isSignedIn: Boolean, plan: ContributionPlan, confirmsAge: Boolean): Boolean =
        isSignedIn && plan.source != null && confirmsAge

    /** The clips section's footer: how well pose tracking followed them, or nothing when it followed them well. */
    fun qualityNote(quality: ContributionPlan.Quality, hasReadyClips: Boolean): String? = when (quality) {
        ContributionPlan.Quality.good -> null
        ContributionPlan.Quality.patchy ->
            "Pose tracking lost the athlete in parts of these clips. They can still help."
        ContributionPlan.Quality.unusable ->
            if (!hasReadyClips) {
                "Only clips marked as you are contributed, and none of these is."
            } else {
                "Pose tracking couldn't follow this video well enough to contribute it. " +
                    "A slo-mo re-record usually helps."
            }
    }
}

/**
 * The offer, before anything is agreed: what contributing is for, what it would send, and that the choice stays in
 * Settings.
 */
@Composable
private fun Invitation() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.AutoMirrored.Outlined.ShowChart,
            contentDescription = null,
            tint = TurnipTheme.colors.secondary,
            modifier = Modifier.size(44.dp),
        )
        Text(
            "Help improve Turnip?",
            style = TurnipTheme.typography.title2.weight(FontWeight.Bold),
            color = TurnipTheme.colors.primary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .semantics { heading() }
                .testTag("contribution-invitation"),
        )
        Text(
            "Your named clips can help improve Turnip's trick detection. Only pose keypoints, each clip's start and " +
                "end, and its trick names would be sent. Your video never leaves this phone.",
            style = TurnipTheme.typography.body,
            color = TurnipTheme.colors.primary,
            textAlign = TextAlign.Center,
        )
        Text(
            "Next, you'll see what's sent and can agree to it. Nothing is sent unless you do, and you can turn " +
                "Contribute named clips on or off in Settings at any time.",
            style = TurnipTheme.typography.footnote,
            color = TurnipTheme.colors.secondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Agreement(
    plan: ContributionPlan,
    account: FarmAccount,
    thumbnail: suspend (ClipListItem) -> Bitmap?,
    confirmsAge: Boolean,
    onConfirmsAgeChange: (Boolean) -> Unit,
    onSignInFailure: (String) -> Unit,
) {
    val footnote = TurnipTheme.typography.footnote
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = GroupedList.sectionInset)
            .padding(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(GroupedList.sectionSpacing),
    ) {
        val qualityNote = ContributionSheet.qualityNote(plan.quality, plan.hasReadyClips)
        GroupedSection(footer = qualityNote?.let { note -> { Text(note) } }) {
            plan.clips.forEach { entry ->
                row(entry.item.id) { ContributionClipRow(entry.item, entry.status, thumbnail) }
            }
        }
        GroupedSection(header = "What's sent") {
            row("payload") { GroupedTextRow(ContributionDisclosure.payload, style = footnote) }
            row("new-names") {
                GroupedTextRow(
                    ContributionDisclosure.newNames,
                    modifier = Modifier.testTag("contribution-new-names"),
                    style = footnote,
                )
            }
            row("ongoing") {
                GroupedTextRow(
                    ContributionDisclosure.ongoing,
                    modifier = Modifier.testTag("contribution-ongoing"),
                    style = footnote,
                )
            }
            row("link-window") { GroupedTextRow(ContributionDisclosure.linkWindow, style = footnote) }
            row("deletion-reach") { GroupedTextRow(ContributionDisclosure.deletionReach, style = footnote) }
            row("consent") {
                GroupedLabelRow(
                    icon = Icons.Outlined.Person,
                    modifier = Modifier.testTag("contribution-consent"),
                    iconTint = TurnipTheme.colors.secondary,
                ) {
                    Text(ContributionDisclosure.consent, style = footnote)
                }
            }
        }
        GroupedSection(footer = { Text(ContributionDisclosure.ageRequirement) }) {
            row("age") {
                GroupedToggleRow(
                    title = ContributionDisclosure.ageConfirmation,
                    checked = confirmsAge,
                    onCheckedChange = onConfirmsAgeChange,
                    modifier = Modifier.testTag("contribution-age"),
                )
            }
        }
        if (!account.isSignedIn) {
            GroupedSection(footer = { Text("Contributing needs a Turnip account. Nothing else in the app does.") }) {
                row("sign-in") {
                    FarmSignInButton(
                        account = account,
                        onFailure = onSignInFailure,
                        modifier = Modifier
                            .padding(horizontal = GroupedList.rowHorizontalPadding, vertical = 6.dp)
                            .testTag("contribution-sign-in"),
                    )
                }
            }
        }
    }
}

/** One clip: its thumbnail, names and length, dimmed with the reason when it stays behind. */
@Composable
private fun ContributionClipRow(
    item: ClipListItem,
    status: ContributionPlan.ClipStatus,
    thumbnail: suspend (ClipListItem) -> Bitmap?,
) {
    var image by remember(item.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id) { image = thumbnail(item) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (status == ContributionPlan.ClipStatus.ready) 1f else 0.5f)
            .padding(horizontal = GroupedList.rowHorizontalPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(TurnipTheme.colors.quaternarySystemFill),
        ) {
            image?.let { bitmap ->
                Image(
                    bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                item.names.joinToString(" · ") { it.name },
                style = TurnipTheme.typography.body.weight(FontWeight.SemiBold),
                color = TurnipTheme.colors.primary,
            )
            Text(item.durationLabel, style = TurnipTheme.typography.caption, color = TurnipTheme.colors.secondary)
            when (status) {
                ContributionPlan.ClipStatus.ready -> Unit
                ContributionPlan.ClipStatus.someoneElse -> Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.People,
                        contentDescription = null,
                        tint = TurnipTheme.colors.secondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        "Someone else. Stays on this phone.",
                        style = TurnipTheme.typography.caption,
                        color = TurnipTheme.colors.secondary,
                    )
                }
                ContributionPlan.ClipStatus.otherPerson -> Text(
                    "Another person in this video. Their clips can't be contributed yet.",
                    style = TurnipTheme.typography.caption,
                    color = TurnipTheme.colors.secondary,
                )
            }
        }
    }
}
