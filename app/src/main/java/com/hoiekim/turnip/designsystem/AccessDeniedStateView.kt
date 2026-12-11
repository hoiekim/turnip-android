package com.hoiekim.turnip.designsystem

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * A permission's denied / restricted empty state: the [StatusStateView] shape, plus an "Open system settings" button
 * to the app's own page in system settings, unless a restriction means system settings can't help either.
 *
 * [openSettingsIdentifier] is the button's test tag, for screens a UI test drives; `null` leaves it unset, so two
 * mounted pages never expose the same identifier.
 */
@Composable
fun AccessDeniedStateView(
    systemImage: ImageVector,
    title: String,
    message: String,
    restricted: Boolean,
    modifier: Modifier = Modifier,
    openSettingsIdentifier: String? = null,
) {
    StatusStateView(systemImage = systemImage, title = title, message = message, modifier = modifier) {
        if (!restricted) {
            val context = LocalContext.current
            Button(
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    )
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        // A device without the system's app-details page: nothing to open.
                    }
                },
                modifier = Modifier
                    .padding(top = 8.dp)
                    .then(if (openSettingsIdentifier != null) Modifier.testTag(openSettingsIdentifier) else Modifier),
            ) {
                Text("Open system settings")
            }
        }
    }
}
