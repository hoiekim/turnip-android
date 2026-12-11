package com.hoiekim.turnip.cliplist

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.drafts.TakePoster
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize

/**
 * A draft's Original tile on Clip List (`docs/UIUX.md` § "Clip List"): the take itself, first in the grid, which Save
 * Clips saves to the gallery along with the clips only while it is on Keep. A tap switches between Keep and Discard,
 * Discard to start with; once Save Clips has saved anything of the draft the choice holds. It shows a frame of the
 * take rather than playing it: the whole take would loop beside clips a few seconds long.
 *
 * [isSelecting]: dimmed and inert while the grid selects clips, which the original isn't one of.
 */
@Composable
fun OriginalTakeTile(
    viewModel: ClipListViewModel,
    side: CGFloat,
    isSelecting: Boolean,
    modifier: Modifier = Modifier,
) {
    var poster by remember { mutableStateOf<Bitmap?>(null) }
    val density = LocalDensity.current.density
    val isSaved = viewModel.originalAssetID != null
    val keeps = viewModel.keepsOriginal || isSaved
    val canChange = viewModel.canChangeKeepsOriginal
    val isEnabled = !isSelecting && canChange
    val curve = AnimationCurve.easeInOut(0.2)
    val posterOpacity by animateFloatAsState(if (keeps) 1f else 0.45f, curve.spec(), label = "posterOpacity")
    val badgeColor by animateColorAsState(
        if (keeps) TurnipTheme.colors.green else Color.Black.copy(alpha = 0.55f),
        curve.spec(),
        label = "badgeColor",
    )
    val stateColor by animateColorAsState(
        if (keeps) TurnipTheme.colors.green else TurnipTheme.colors.tertiarySystemFill,
        curve.spec(),
        label = "stateColor",
    )

    LaunchedEffect(side) {
        // A little way into the take, past a start that is usually someone walking away from the phone; twice the
        // side, so the frame's short side still fills the square.
        val pixelSide = side * density * 2
        poster = TakePoster.image(viewModel.sourceAsset, 0.25, CGSize(pixelSide, pixelSide))
    }

    val label = ClipListAccessibility.originalLabel
    val value = ClipListAccessibility.originalValue(keeps, isSaved)
    val hint = if (canChange && !isSelecting) ClipListAccessibility.originalHint(keeps) else null
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .alpha(if (isSelecting) 0.4f else 1f)
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = value
                role = Role.Button
                onClick(label = hint) {
                    if (!isSelecting) viewModel.toggleKeepsOriginal()
                    true
                }
                if (!isEnabled) disabled()
                testTag = "clip-list-original"
            },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(side.dp)
                .clip(shape)
                .clickable(enabled = isEnabled, onClick = viewModel::toggleKeepsOriginal)
                .background(TurnipTheme.colors.secondarySystemBackground),
        ) {
            poster?.let { image ->
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    // Discard reads as the take going away: the frame fades back.
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(posterOpacity),
                )
            }
            // Green with a check while the take is kept, as a saved clip's badge is; a trash can on a dark circle
            // while it goes.
            Box(
                Modifier
                    .padding(8.dp)
                    .size(OriginalTakeTile.badgeDiameter.dp)
                    .background(badgeColor, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (keeps) Icons.Filled.Check else Icons.Outlined.Delete,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(glyphSize(TurnipTheme.typography.footnote.fontSize.value)),
                )
            }
        }
        // "Original", then what Save Clips does with it, on one line under the tile like a clip's length and names.
        Row(
            Modifier.width(side.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Original",
                style = TurnipTheme.typography.caption,
                color = TurnipTheme.colors.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                OriginalTakeTile.stateLabel(keeps, isSaved),
                style = TurnipTheme.typography.caption.weight(FontWeight.SemiBold),
                color = if (keeps) Color.White else TurnipTheme.colors.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .background(stateColor, CircleShape)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}

/** [OriginalTakeTile]'s statics. */
object OriginalTakeTile {
    const val badgeDiameter: CGFloat = 32.0

    /** The caption's state chip: "Saved" once the take is in the gallery, else what Save Clips does with it. */
    fun stateLabel(keeps: Boolean, isSaved: Boolean): String {
        if (isSaved) return "Saved"
        return if (keeps) "Keep" else "Discard"
    }
}
