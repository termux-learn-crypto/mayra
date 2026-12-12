package com.happycoding.termux.ui.screens

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.backHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberKeyboardKnobs
import androidx.compose.foundation.rememberSoftKeys
import androidx.compose.foundation.text.keyboardActions
import androidx.compose.foundation.text.keyboardShortcut
import androidx.compose.foundation.text.keyboardType
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.interactionSource
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEvent.Actions
import androidx.compose.ui.input.key.KeyParser
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.keyCode
import androidx.compose.ui.input.key.keyIsDown
import androidx.compose.ui.input.key.keyEvent
import androidx.compose.ui.input.key.keyEventIsSurpressingModifiers
import androidx.compose.ui.input.key.keyboard
import androidx.compose.ui.input.key.keyboardCapitalize
import androidx.compose.ui.input.key.keyboardType
import androidx.compose.ui.input.key.lookUpKeyCode
import androidx.compose.ui.input.key.parseKey
import androidx.compose.ui.input.key.remainingText
import androidx.compose.ui.input.key.rememberKeyboardShortcuts
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.PaddingArrangement
import androidx.compose.ui.layout.Row
import androidx.compose.ui.layout.Column
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalRootView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.viewinterop.viewBinding
import androidx.lifecycle.viewmodel.compose.viewModel
import com.happycoding.termux.R
import com.happycoding.termux.core.TerminalSessionManager
import com.happycoding.termux.viewmodel.TermuxViewModel

@Composable
fun TerminalScreen(navController: androidx.navigation.NavController?) {

    var backPressed by remember { mutableStateOf(false) }

    // Back handler to exit app
    backHandler(
        enabled = !backPressed,
        onBack = {
            backPressed = true
        }
    ) {

        // Top Bar
        val currentBackPressTime = remember { mutableStateOf<Long>(0) }
        TopAppBar(
            title = {
                Text(text = "HappyCoding Terminal")
            },
            navigationIcon = {
                IconButton(onClick = {
                    // Open drawer or settings
                }) {
                    Icon(Icons.Filled.Menu, "Menu")
                }
            },
            actions = {
                RightAlignment {
                    Button(onClick = {}) {
                        Text("Settings")
                    }
                }
            }
        )

        // Terminal view area
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(UITheme.materialGrey900)
        ) {
            // AndroidView to host the terminal emulator
            AndroidView(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                factory = { ctx ->
                    // Host the Termux terminal emulator
                    // This is a simplified view - in production, we'd integrate the native terminal
                    val terminalView = android.widget.TextView(ctx)
                    terminalView.setBackgroundColor(android.graphics.Color.BLACK)
                    terminalView.setTextColor(android.graphics.Color.GREEN)
                    terminalView.setText(
                        "HappyCoding Terminal\n\n" +
                        "Bootstrap status: ${BootstrapInstaller().state.value}\n" +
                        "Type commands to interact with the Linux environment\n" +
                        "\n" +
                        "Supported keys:\n" +
                        "ESC - Exit/Reset\n" +
                        "TAB - Tab completion\n" +
                        "CTRL - Control modifier\n" +
                        "ALT - Alt modifier\n" +
                        "/ - Search\n" +
                        "- - Split screen\n"
                    )
                    terminalView
                }
            ) {
                // Dispose callback
            }

            // Custom keyboard at the bottom
            KeyboardBar()
        }
    }
}

/** Custom keyboard bar with ESC TAB CTRL ALT / - keys. */
@Composable
fun KeyboardBar() {
    Row(
        modifier = Modifier
            .fillMaxHeight()
            .background(UITheme.materialGrey800),
        horizontalArrangement = Arrangement.Exactly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // ESC key
        keyButton("ESC", UITheme.materialGrey700, UITheme.materialGrey500)

        // TAB key
        keyButton("TAB", UITheme.materialGrey700, UITheme.materialGrey500)

        // CTRL key
        keyButton("CTRL", UITheme.materialGrey700, UITheme.materialGrey500)

        // ALT key
        keyButton("ALT", UITheme.materialGrey700, UITheme.materialGrey500)

        // / key
        keyButton("/", UITheme.materialGrey700, UITheme.materialGrey500)

        // - key
        keyButton("-", UITheme.materialGrey700, UITheme.materialGrey500)
    }
}

@Composable
fun keyButton(text: String, bgColor: Color, fgColor: Color) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .padding(2.dp),
        background = bgColor,
        contentAlignment = Alignment.Center,
        clickable = true,
        onClick = {
            // Handle key press
        }
    ) {
        Text(
            text = text,
            color = fgColor,
            style = Typography.body1
        )
    }
}