package com.hoiekim.turnip.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.photos.PhotoAssetDeleter
import com.hoiekim.turnip.photos.PhotoLibraryError

/**
 * Removes saved clips from the clip library (`docs/PROFILE_DESIGN.md` §5.2), deleting their videos from the gallery
 * first when the user chose that too: the Clip view's delete, Needs a name's remove, and a trick's clips removed
 * together. The system asks its own confirmation before it deletes (MediaStore's delete request), once for all of
 * them; declining it is the user changing their mind, so every clip stays, with its video, and nothing is reported.
 */
data class LibraryClipRemoval(
    val library: ClipLibrary,
    /**
     * Deletes the videos with these `MediaAsset.localIdentifier`s in one gallery change. Injected so tests needn't
     * reach the gallery.
     */
    val deleteVideos: suspend (assetIdentifiers: List<String>) -> Unit = { identifiers ->
        PhotoAssetDeleter().delete(assetIdentifiers = identifiers)
    },
) {
    /**
     * Whether the clips left the library: `false` when the user declined the system's confirmation. Any other failure
     * to delete the videos throws, and keeps every clip too.
     */
    suspend fun remove(clips: List<LibraryClip>, alsoFromPhotos: Boolean): Boolean {
        if (clips.isEmpty()) return false
        if (alsoFromPhotos) {
            try {
                deleteVideos(clips.map { it.exportAssetID })
            } catch (error: PhotoLibraryError) {
                if (error.code == PhotoLibraryError.Code.userCancelled) return false
                throw error
            }
        }
        library.delete(clips.map { it.id }.toSet())
        return true
    }
}

/**
 * The clips a removal asks about, taken when the user asks to remove them, and whether any of their videos is still in
 * the gallery to offer deleting: read once, there, rather than each time the screen under the confirmation draws.
 */
data class LibraryClipRemovalPrompt(
    val clips: List<LibraryClip>,
) {
    val offersPhotos: Boolean = LibraryClipMedia.anyInPhotos(clips)
}

/**
 * The confirmation every removal of saved clips asks first ([LibraryClipRemoval]), while [prompt] is set: from the
 * Profile alone, or with their videos from the gallery too, offered while any of them is still there. [remove] gets
 * the prompt's clips and whether the videos go too. The `libraryClipRemovalDialog` view modifier: place it anywhere in
 * the screen's composition; it draws nothing while [prompt] is null.
 */
@Composable
fun LibraryClipRemovalDialog(
    prompt: LibraryClipRemovalPrompt?,
    onPromptChange: (LibraryClipRemovalPrompt?) -> Unit,
    remove: (clips: List<LibraryClip>, alsoFromPhotos: Boolean) -> Unit,
) {
    val shown = prompt ?: return
    val one = shown.clips.size == 1
    ConfirmationDialog(
        title = ProfileAccessibility.removalTitle(shown.clips.size),
        message = if (one) "What this clip earned stays earned." else "What these clips earned stays earned.",
        actions = listOfNotNull(
            ConfirmationAction("Remove from Profile", isDestructive = true) { remove(shown.clips, false) },
            if (shown.offersPhotos) {
                ConfirmationAction(
                    if (one) "Remove and Delete Video from Gallery" else "Remove and Delete Videos from Gallery",
                    isDestructive = true,
                ) { remove(shown.clips, true) }
            } else {
                null
            },
        ),
        onDismiss = { onPromptChange(null) },
    )
}

/** One of a [ConfirmationDialog]'s buttons: SwiftUI's `Button(_:role:action:)` in a `confirmationDialog`. */
internal data class ConfirmationAction(
    val title: String,
    val isDestructive: Boolean = false,
    val testTag: String? = null,
    val action: () -> Unit,
)

/**
 * SwiftUI's `confirmationDialog` with a visible title: an alert whose choices stack one above the other, the
 * destructive ones in red, with Cancel last. Any choice dismisses it first, as the iOS dialog goes before its button's
 * action runs; Cancel, a tap outside and Back only dismiss.
 */
@Composable
internal fun ConfirmationDialog(
    title: String,
    message: String?,
    actions: List<ConfirmationAction>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(title) },
        text = message?.let { shown -> { Text(shown) } },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                for (choice in actions) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            choice.action()
                        },
                        colors = if (choice.isDestructive) {
                            ButtonDefaults.textButtonColors(contentColor = TurnipTheme.colors.red)
                        } else {
                            ButtonDefaults.textButtonColors()
                        },
                        modifier = choice.testTag?.let { Modifier.testTag(it) } ?: Modifier,
                    ) {
                        Text(choice.title)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
