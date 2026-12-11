package com.hoiekim.turnip.cliplist

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hoiekim.turnip.contribution.ContributionOutbox
import com.hoiekim.turnip.contribution.FarmAccount
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.trickmodel.WindowEmbeddings

// UI contract (wave 2): the cliplist-ui part replaces this with the real composable, same signature.

@Composable
fun ClipListView(
    items: List<ClipListItem>,
    poseFrames: List<PoseFrameResult> = emptyList(),
    people: List<PoseTrack> = emptyList(),
    windowEmbeddings: List<WindowEmbeddings> = emptyList(),
    asset: AVURLAsset,
    assetIdentifier: String,
    duration: TimeInterval,
    draft: ClipListDraft? = null,
    loader: ClipThumbnailLoader = ClipThumbnailLoader(),
    showsNoTricksFound: Boolean = false,
    vocabulary: VocabularyStore = VocabularyStore.shared,
    account: FarmAccount = FarmAccount.shared,
    outbox: ContributionOutbox = ContributionOutbox.shared,
    popToRoot: () -> Unit = {},
    analyze: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")
