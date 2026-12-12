package com.happycoding.termux.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberSlider
import androidx.compose.foundation.text.keyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.file.FileApi
import androidx.compose.ui.unit.dp
import com.happycoding.termux.R
import com.happycoding.termux.core.TerminalSessionManager
import java.io.File

@Composable
fun FileManagerScreen(navController: androidx.navigation.NavController?) {

    var selectedPath by remember { mutableStateOf("$") }
    var refreshTriggered by remember { mutableStateOf(false) }

    // Get home directory
    val homeDir = TerminalSessionManager().getHomeDir()
    val homeFiles = File(homeDir).listFiles()?.sortedBy { it.name } ?: emptyList()

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.Start
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "File Manager",
                style = Typography.h6
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { /* refresh */ }) {
                Text("Refresh")
            }
        }

        // Home directory path
        Text(
            text = "Home: $homeDir",
            style = Typography.body1,
            color = UITheme.materialGrey400
        )

        // File list
        if (homeFiles.isNotEmpty()) {
            ScrollableColumn {
                homeFiles.forEach { file ->
                    FileItem(file = file)
                }
            }
        } else {
            Text(
                text = "No files in home directory",
                style = Typography.body1,
                color = UITheme.materialGrey500,
                modifier = Modifier.padding(top = 32.dp)
            )
        }
    }
}

/** File list item. */
@Composable
fun FileItem(file: File) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        clickable = true,
        onClick = {
            // Handle file click
        }
    ) {
        // Icon based on file type
        val isDir = file.isDirectory
        val icon = if (isDir) "📁" else "📄"

        Text(
            text = icon,
            modifier = Modifier.width(24.dp).padding(end = 8.dp)
        )

        Text(
            text = file.name,
            style = Typography.body1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        // Size for files
        if (!isDir) {
            Text(
                text = "${file.length()} bytes",
                style = Typography.caption,
                color = UITheme.materialGrey500
            )
        }
    }
}

/** Scrollable column composition. */
@Composable
fun ScrollableColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(
                rememberScrollState(0)
            ),
        modifier = modifier
    ) {
        content()
    }
}