package com.group17.agent.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.home.Connection

/** Tonal chip with the agent's connection state; tap to re-check. */
@Composable
fun StatusChip(connection: Connection, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ok = connection == Connection.READY_ON_DEVICE || connection == Connection.READY_PC
    val label = when (connection) {
        Connection.CHECKING -> "Checking…"
        Connection.READY_ON_DEVICE -> "Ready · runs on this phone"
        Connection.READY_PC -> "Ready · connected to PC agent"
        Connection.SERVICE_OFF -> "Accessibility service off"
        Connection.PC_UNREACHABLE -> "PC agent not reachable"
    }
    val icon = when {
        connection == Connection.CHECKING -> Icons.Rounded.Sync
        ok -> Icons.Rounded.CheckCircle
        else -> Icons.Rounded.CloudOff
    }
    val scheme = MaterialTheme.colorScheme
    AssistChip(
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
        modifier = modifier,
        colors = AssistChipDefaults.assistChipColors(
            containerColor = if (ok) scheme.primaryContainer else if (connection == Connection.CHECKING)
                scheme.surfaceVariant else scheme.errorContainer,
            labelColor = if (ok) scheme.onPrimaryContainer else if (connection == Connection.CHECKING)
                scheme.onSurfaceVariant else scheme.onErrorContainer,
            leadingIconContentColor = if (ok) scheme.onPrimaryContainer else if (connection == Connection.CHECKING)
                scheme.onSurfaceVariant else scheme.onErrorContainer,
        ),
        border = null,
    )
}
