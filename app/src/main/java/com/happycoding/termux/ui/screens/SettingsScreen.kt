package com.happycoding.termux.ui.screens

import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.isFocused
import androidx.compose.foundation.text.keyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.keyEvent
import androidx.compose.ui.input.key.keyCode
import androidx.compose.ui.input.key.keyIsDown
import androidx.compose.ui.input.key.lookUpKeyCode
import androidx.compose.ui.input.key.parseKey
import androidx.compose.ui.unit.dp
import com.happycoding.termux.R
import com.happycoding.termux.core.BootstrapInstaller
import com.happycoding.termux.core.GitHubUpdater
import com.happycoding.termux.viewmodel.TermuxViewModel

@Composable
fun SettingsScreen(navController: androidx.navigation.NavController?, viewModel: TermuxViewModel?) {

    var fontSize by remember { mutableStateOf(16) }
    var selectedTheme by remember { mutableStateOf("Light") }
    var checkUpdateTriggered by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.Start
    ) {
        // Section: Appearance
        Text(
            text = "Appearance",
            style = Typography.h6,
            modifier = Modifier.padding(top = 8.dp)
        )

        // Font Size
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Font Size:",
                style = Typography.body1,
                width = 100.dp
            )
            TextField(
                value = fontSize.toString(),
                onValueChange = { fontSize = it.toInt() },
                modifier = Modifier.weight(1f),
                inputType = inputType(48) // number
            )
            Text("$fontSize sp")
        }

        // Theme
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Theme:",
                style = Typography.body1,
                width = 100.dp
            )
            Column {
                Row {
                    TextButton(
                        selected = selectedTheme == "Light",
                        onClick = { selectedTheme = "Light" }
                    ) {
                        Text("Light")
                    }
                    TextButton(
                        selected = selectedTheme == "Dark",
                        onClick = { selectedTheme = "Dark" }
                    ) {
                        Text("Dark")
                    }
                }
                Text("App theme mode")
            }
        }

        // Section: Bootstrap
        Text(
            text = "Bootstrap",
            style = Typography.h6,
            modifier = Modifier.padding(top = 24.dp)
        )

        // Re-install Bootstrap
        if (BootstrapInstaller().state.value != "already_done") {
            Button(
                onClick = {
                    BootstrapInstaller().install()
                }
            ) {
                Text("Re-install Bootstrap")
            }
        } else {
            Text("Bootstrap: Installed", style = Typography.body1, color = UITheme.materialGreen500)
        }

        // Section: Updates
        Text(
            text = "Updates",
            style = Typography.h6,
            modifier = Modifier.padding(top = 24.dp)
        )

        // Check for Update
        Button(
            onClick = {
                GitHubUpdater().checkForUpdates()
                checkUpdateTriggered = true
            }
        ) {
            Text("Check for Update")
        }

        // Update info
        val updaterState = GitHubUpdater().state.value
        when (updaterState) {
            "update_available" -> {
                Text("New version available!", style = Typography.body1, color = UITheme.materialBlue500)
            }
            else -> {
                Text("You are on the latest version", style = Typography.body1)
            }
        }
    }
}