package com.example.copyfi.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.copyfi.model.AppConfig
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.SectionHeader
import com.example.copyfi.ui.components.SettingSwitchRow
import com.example.copyfi.ui.state.CopyFiAction
import java.security.SecureRandom

@Composable
fun SettingsScreen(
    config: AppConfig,
    onAction: (CopyFiAction) -> Unit,
    onPickReceiveDir: () -> Unit,
) {
    var deviceName by remember(config.device_name) { mutableStateOf(config.device_name) }
    var pinCode by remember(config.pin_code) { mutableStateOf(config.pin_code) }
    var showPin by remember { mutableStateOf(false) }

    val friendlyFolder = remember(config.receive_dir) {
        val name = config.receive_dir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
        if (name.isBlank()) "Downloads" else "Downloads / $name"
    }

    val hasPendingEdits = deviceName != config.device_name || pinCode != config.pin_code
    fun updateCfg(transform: (AppConfig) -> AppConfig) = onAction(CopyFiAction.UpdateConfig(transform))

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            CopyFiCard {
                SectionHeader("Device")
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it.take(48) },
                    label = { Text("Device name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text("Save folder", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        friendlyFolder,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = onPickReceiveDir) { Text("Change") }
                }
                Spacer(Modifier.height(12.dp))
                Text("Appearance", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(6.dp))
                val themes = listOf("system" to "System", "light" to "Light", "dark" to "Dark")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    themes.forEachIndexed { idx, (key, lbl) ->
                        SegmentedButton(
                            selected = config.theme == key,
                            onClick = { updateCfg { it.copy(theme = key) } },
                            shape = SegmentedButtonDefaults.itemShape(idx, themes.size),
                            label = { Text(lbl) },
                        )
                    }
                }
            }
        }

        item {
            CopyFiCard {
                SectionHeader("Security & Privacy")
                Spacer(Modifier.height(6.dp))
                SettingSwitchRow(
                    title = "Private transfers",
                    subtitle = "Automatically protect files sent between CopyFi devices",
                    checked = config.encrypt_transfers,
                    onCheckedChange = { v -> updateCfg { it.copy(encrypt_transfers = v) } },
                )
                SettingSwitchRow(
                    title = "Confirm before receiving",
                    subtitle = "Review files and destination before saving",
                    checked = config.require_dest_confirm,
                    onCheckedChange = { v -> updateCfg { it.copy(require_dest_confirm = v) } },
                )
                SettingSwitchRow(
                    title = "Require PIN for browser drops",
                    subtitle = "Protect the QR link with a private PIN",
                    checked = config.require_pin,
                    onCheckedChange = { v -> updateCfg { it.copy(require_pin = v) } },
                )
                if (config.require_pin) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = pinCode,
                            onValueChange = { pinCode = it.take(12) },
                            label = { Text("PIN") },
                            singleLine = true,
                            visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPin = !showPin }) {
                                    Icon(
                                        if (showPin) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (showPin) "Hide PIN" else "Show PIN",
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                val newPin = (100000 + SecureRandom().nextInt(900000)).toString()
                                pinCode = newPin
                                updateCfg { it.copy(pin_code = newPin) }
                            },
                        ) { Text("Random") }
                    }
                }
            }
        }

        item {
            CopyFiCard {
                SectionHeader("Background")
                Spacer(Modifier.height(6.dp))
                SettingSwitchRow(
                    title = "Stay ready in background",
                    subtitle = "Keep receiving files while app is minimized",
                    checked = config.run_in_background,
                    onCheckedChange = { v -> updateCfg { it.copy(run_in_background = v) } },
                )
                SettingSwitchRow(
                    title = "Notifications",
                    subtitle = "Show alerts for incoming files and pairing",
                    checked = config.desktop_notifications,
                    onCheckedChange = { v -> updateCfg { it.copy(desktop_notifications = v) } },
                )
            }
        }

        if (hasPendingEdits) {
            item {
                Button(
                    onClick = {
                        updateCfg { cur ->
                            val cleanPin = pinCode.trim().let { if (it.length in 4..12) it else cur.pin_code }
                            cur.copy(
                                device_name = deviceName.trim().ifBlank { cur.device_name }.take(48),
                                pin_code = cleanPin,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save Changes")
                }
            }
        }
    }
}
