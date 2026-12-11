package com.hoiekim.turnip.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hoiekim.turnip.contribution.ContributionOutbox
import com.hoiekim.turnip.contribution.FarmAccount

// UI contract (wave 2): the processing-ui part replaces this with the real composable, same signature.

@Composable
fun SettingsView(
    settings: TurnipSettingsStore,
    account: FarmAccount = FarmAccount.shared,
    outbox: ContributionOutbox = ContributionOutbox.shared,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
): Unit = TODO("stub")
