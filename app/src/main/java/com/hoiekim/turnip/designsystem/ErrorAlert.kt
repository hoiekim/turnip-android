package com.hoiekim.turnip.designsystem

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/**
 * The app's one-button failure alert (iOS's `errorAlert(_:message:)`): shown while [message] is non-null, and
 * dismissing it clears [message] through [onMessageChange], so the owning state is the only source of truth for
 * whether the alert is up. Place it anywhere in the screen's composition; it draws nothing while [message] is null.
 */
@Composable
fun ErrorAlert(title: String, message: String?, onMessageChange: (String?) -> Unit) {
    if (message == null) return
    AlertDialog(
        onDismissRequest = { onMessageChange(null) },
        confirmButton = {
            TextButton(onClick = { onMessageChange(null) }) {
                Text("OK")
            }
        },
        title = { Text(title) },
        text = { Text(message) },
    )
}
