package com.hoiekim.turnip.contribution

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowCircleUp
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.AppEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Settings' Contribution section (`docs/CONTRIBUTION_DESIGN.md` §3.3, §5.4): the Contribute named clips switch, what
 * is still waiting to send, then Sign in with Google, sign out, and deleting the farm account with every
 * contribution. Shown only when the build points at a farm. Where contributing isn't offered (`ContributionRegion`),
 * the switch and sign-in are hidden, and an account already signed in can still sign out or be deleted.
 *
 * The static helpers the section's tests call; the composable is [FarmAccountSection] below.
 */
object FarmAccountSection {
    /** The one way to delete the account, which deletes every contribution with it. */
    const val deletionTitle = "Delete My Account"

    /**
     * What is waiting, and what it waits for: a sign-in, or an agreement the farm asked for again
     * (`CONSENT_REQUIRED`), which the next save's contribution sheet asks for.
     */
    fun waitingMessage(count: Int, isSignedIn: Boolean, hasConsented: Boolean): String {
        val waiting = if (count == 1) "1 clip waiting to send." else "$count clips waiting to send."
        if (!isSignedIn) return "$waiting Sign in to finish."
        if (!hasConsented) return "$waiting ${ContributionDisclosure.agreeToFinish}"
        return waiting
    }
}

/**
 * A section of [com.hoiekim.turnip.settings.SettingsView]'s list (see the [FarmAccountSection] object for what it
 * holds). iOS's `@Binding var contributesClips` is [contributesClips] with [onContributesClipsChange]. Background
 * uploads say nothing on their own, so the waiting row is where a queue stuck behind an expired session gets
 * noticed.
 */
@Composable
fun FarmAccountSection(
    account: FarmAccount,
    outbox: ContributionOutbox,
    contributesClips: Boolean,
    onContributesClipsChange: (Boolean) -> Unit,
    availability: ContributionRegion.Availability,
    modifier: Modifier = Modifier,
) {
    var isConfirmingDeletion by remember { mutableStateOf(false) }
    var failureMessage by remember { mutableStateOf<String?>(null) }
    val isContributingOffered = availability == ContributionRegion.Availability.available

    GroupedSection(
        // Inset from the list's edges, as the other sections of Settings' inset-grouped list are.
        modifier = modifier.padding(horizontal = GroupedList.sectionInset),
        header = "Contribution",
        footer = {
            if (isContributingOffered) {
                Text(
                    "${ContributionDisclosure.contributeSwitch} ${ContributionDisclosure.newNames} " +
                        ContributionDisclosure.accountFooter,
                )
            } else {
                Text(
                    ContributionDisclosure.unavailable(availability),
                    modifier = Modifier.testTag("settings-contribution-unavailable"),
                )
            }
        },
    ) {
        if (isContributingOffered) {
            row("contribute") {
                GroupedToggleRow(
                    title = "Contribute named clips",
                    checked = contributesClips,
                    onCheckedChange = onContributesClipsChange,
                    modifier = Modifier.testTag("settings-contribute-clips"),
                )
            }
        }
        val waitingCount = outbox.waitingClipCount
        if (waitingCount > 0) {
            row("waiting") {
                val message = FarmAccountSection.waitingMessage(
                    count = waitingCount,
                    isSignedIn = account.isSignedIn,
                    hasConsented = account.credentials.hasConsented,
                )
                GroupedLabelRow(
                    icon = Icons.Outlined.ArrowCircleUp,
                    modifier = Modifier
                        .testTag("settings-contribution-waiting")
                        .clearAndSetSemantics { contentDescription = message },
                ) {
                    Text(message)
                }
            }
        }
        if (account.isSignedIn) {
            row("signed-in") {
                GroupedLabelRow(
                    icon = Icons.Outlined.Verified,
                    modifier = Modifier.testTag("settings-farm-signed-in"),
                ) {
                    Text("Signed in with Google")
                }
            }
            row("sign-out") {
                GroupedButtonRow(
                    title = "Sign Out",
                    onClick = { AppEnvironment.appScope.launch(Dispatchers.Main.immediate) { account.signOut() } },
                    enabled = !account.isWorking,
                    modifier = Modifier.testTag("settings-farm-sign-out"),
                )
            }
            row("delete") {
                GroupedButtonRow(
                    title = FarmAccountSection.deletionTitle,
                    onClick = { isConfirmingDeletion = true },
                    enabled = !account.isWorking,
                    isDestructive = true,
                    modifier = Modifier.testTag("settings-farm-delete-account"),
                )
            }
        } else if (isContributingOffered) {
            row("sign-in") {
                FarmSignInButton(
                    account = account,
                    onFailure = { failureMessage = it },
                    modifier = Modifier
                        .padding(horizontal = GroupedList.rowHorizontalPadding, vertical = 6.dp)
                        .testTag("settings-farm-sign-in"),
                )
            }
        }
    }

    if (isConfirmingDeletion) {
        AlertDialog(
            onDismissRequest = { isConfirmingDeletion = false },
            title = { Text("Delete your Turnip account?") },
            text = {
                Text(ContributionDisclosure.deletionMessage, modifier = Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        isConfirmingDeletion = false
                        AppEnvironment.appScope.launch(Dispatchers.Main.immediate) {
                            try {
                                outbox.deleteAccount()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failureMessage = e.localizedDescription
                            }
                        }
                    },
                ) {
                    Text(FarmAccountSection.deletionTitle, color = TurnipTheme.colors.red)
                }
            },
            dismissButton = {
                TextButton(onClick = { isConfirmingDeletion = false }) { Text("Cancel") }
            },
        )
    }
    ErrorAlert("Couldn't finish", failureMessage) { failureMessage = it }
}

/**
 * The Sign in with Google button, wired to the farm account: iOS's system Sign in with Apple button in its white
 * style. Shared by Settings and the contribution sheet, the two places a user can sign in. Credential Manager shows
 * its account picker over the hosting activity; a dismissed picker is not a failure. The sign-in outlives the
 * screen, as iOS's `Task` does, so a session the farm grants is kept even if the sheet closes meanwhile.
 */
@Composable
fun FarmSignInButton(account: FarmAccount, onFailure: (String) -> Unit, modifier: Modifier = Modifier) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val latestOnFailure by rememberUpdatedState(onFailure)
    val isEnabled = !account.isWorking
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(FarmSignInButton.height)
            .alpha(if (isEnabled) 1f else 0.5f)
            .background(Color.White, CircleShape)
            .border(BorderStroke(1.dp, FarmSignInButton.stroke), CircleShape)
            .clickable(enabled = isEnabled, role = Role.Button) {
                val host: Context = activity ?: context
                AppEnvironment.appScope.launch(Dispatchers.Main.immediate) {
                    try {
                        account.signIn(CredentialManagerGoogleSignIn(host))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        latestOnFailure(e.localizedDescription)
                    }
                }
            }
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(FarmSignInButton.googleLogo, contentDescription = null, modifier = Modifier.size(20.dp))
        Text(
            "Sign in with Google",
            style = TurnipTheme.typography.body.weight(FontWeight.Medium),
            color = FarmSignInButton.text,
        )
    }
}

/** The button's look, from Google's sign-in branding: a white fill, a grey edge, and the four-colour "G". */
object FarmSignInButton {
    val height = 44.dp
    val stroke = Color(0xFF747775)
    val text = Color(0xFF1F1F1F)

    val googleLogo: ImageVector by lazy {
        ImageVector.Builder(
            name = "GoogleG",
            defaultWidth = 20.dp,
            defaultHeight = 20.dp,
            viewportWidth = 48f,
            viewportHeight = 48f,
        ).apply {
            logoPaths.forEach { (color, path) -> addPath(addPathNodes(path), fill = SolidColor(Color(color))) }
        }.build()
    }

    private val logoPaths = listOf(
        0xFFEA4335 to "M24 9.5c3.54 0 6.71 1.22 9.21 3.6l6.85-6.85C35.9 2.38 30.47 0 24 0 14.62 0 6.51 5.38 2.56 " +
            "13.22l7.98 6.19C12.43 13.72 17.74 9.5 24 9.5z",
        0xFF4285F4 to "M46.98 24.55c0-1.57-.15-3.09-.38-4.55H24v9.02h12.94c-.58 2.96-2.26 5.48-4.78 7.18l7.73 " +
            "6c4.51-4.18 7.09-10.36 7.09-17.65z",
        0xFFFBBC05 to "M10.53 28.59c-.48-1.45-.76-2.99-.76-4.59s.27-3.14.76-4.59l-7.98-6.19C.92 16.46 0 20.12 0 " +
            "24c0 3.88.92 7.54 2.56 10.78l7.97-6.19z",
        0xFF34A853 to "M24 48c6.48 0 11.93-2.13 15.89-5.81l-7.73-6c-2.15 1.45-4.92 2.3-8.16 2.3-6.26 " +
            "0-11.57-4.22-13.47-9.91l-7.98 6.19C6.51 42.62 14.62 48 24 48z",
    )
}

/** `Error.localizedDescription`: the exception's message, or its description when it has none. */
internal val Throwable.localizedDescription: String get() = localizedMessage ?: toString()

/**
 * The words the farm requires at contribution consent and again at account deletion (`BACKEND_DESIGN.md` §7.1), kept
 * in one place so the two can't drift apart.
 */
object ContributionDisclosure {
    const val payload = "Sends pose keypoints, the clip's start and end, and its trick names. " +
        "Your video never leaves this phone."
    const val linkWindow = "Contributions stay linked to your account until you delete it, " +
        "or until it goes 24 months without use."

    /**
     * Keeps "trained" where the rest of the contribution copy says "improve": it states what deletion can't undo,
     * models that already exist, rather than inviting any training (`CONTRIBUTION_DESIGN.md` §3.3).
     */
    const val deletionReach = "Deleting your account deletes all your contributions. Models already trained on them " +
        "stay as they are. Backups of the farm keep deleted data for up to 30 days."

    /** Labels come only from the vocabulary (`BACKEND_DESIGN.md` §1.2.25). */
    const val newNames = "Only trick names in Turnip's shared vocabulary go with a clip. A new name is sent on its " +
        "own, without the clip, as a suggestion to add to the vocabulary."
    const val consent = "Only clips marked as you are contributed. Clips marked as someone else stay on this phone."
    const val ongoing = "You're only asked this once. After you agree, the named clips of you in each video you save " +
        "are sent in the background without asking again. Turn off Contribute named clips in Settings to stop."
    const val unavailableHere = "Contributing clips isn't available in your country or region."

    /**
     * Android's counterpart of iOS's App Store account requirement: no country or region could be read off this
     * phone (`ContributionRegion.Availability.needsRegion`).
     */
    const val needsRegion = "Contributing clips needs a country or region set on this phone."

    /** Why contributing isn't offered, for Settings' footer. */
    fun unavailable(availability: ContributionRegion.Availability): String =
        if (availability == ContributionRegion.Availability.needsRegion) needsRegion else unavailableHere

    const val agreeToFinish = "Your next save asks you to agree to the contribution terms, then they send."
    const val ageConfirmation = "I'm 16 or older"
    const val ageRequirement = "You need to be 16 or older to contribute clips."
    const val contributeSwitch = "With Contribute named clips on, your first save asks before anything is sent. " +
        "After you agree, each save sends its named clips in the background, and an interrupted upload picks up " +
        "again by itself. Turning this off cancels what's still waiting."
    const val accountFooter = "Signing in lets you contribute named clips to help improve Turnip's trick detection. " +
        "Nothing else in the app needs an account."
    val accountDeletion: String
        get() = "$linkWindow $deletionReach"

    /**
     * What deletion reaches: every contribution, including ones this phone holds no key for, which the farm deletes
     * by the account they are linked to (`BACKEND_DESIGN.md` §7.3).
     */
    const val deletionSummary = "Deletes your account and all your contributions, including ones this phone can't " +
        "find, such as ones from an earlier install."

    /** The confirmation: what deletion reaches, then the disclosure again. */
    val deletionMessage: String
        get() = "$deletionSummary\n\n$accountDeletion"

    /**
     * The version of the words the sheet shows. An agreement counts only for the version it was given to
     * (`FarmCredentials.hasConsented`), so bumping this asks every account again on its next save. Bump it whenever
     * a line the sheet shows changes what the user agrees to. The farm records the version with the agreement
     * (`POST /api/consent`) and refuses uploads from an account that hasn't agreed to its current one
     * (`BACKEND_DESIGN.md` §7.3). Version 1 was the wording before clips of someone else stayed behind and before
     * the 16-or-older confirmation; versions 1 and 2 said contributions were unlinked 30 days after their last edit.
     * Version 3 keeps the link until the account is deleted. Its deletion words changed before any release, from
     * keeping short training segments to deleting everything, so the version stayed 3: no one had agreed to the
     * earlier version-3 words.
     *
     * On Android the words differ from iOS's only where they name the platform ("phone" for "iPhone"), which
     * changes nothing agreed to, so the version is the same.
     */
    const val version = 3
}
