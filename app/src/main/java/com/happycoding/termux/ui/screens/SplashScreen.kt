package com.happycoding.termux.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Fillable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.contentAlpha
import androidx.compose.ui.layout.size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.happycoding.termux.R
import com.happycoding.termux.core.BootstrapInstaller
import com.happycoding.termux.viewmodel.TermuxViewModel

@Composable
fun SplashScreen(navController: androidx.navigation.NavController?, viewModel: TermuxViewModel?) {

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // App Logo
        Text(
            text = "🦊", // Fox logo for HappyCoding Termux
            style = Typography.h1,
            modifier = Modifier.padding(bottom = 24.dp)
        )

        // App Name
        Text(
            text = "HappyCoding Termux",
            style = Typography.h5,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        // Description
        Text(
            text = "A Termux clone with Linux Bootstrap inside Android",
            style = typography.body2,
            color = UITheme.materialGrey600,
            modifier = Modifier.padding(bottom = 32.dp)
        )

        // Progress area
        Box(modifier = Modifier.fillMaxSize()) {
            val progress by viewModel?.bootstrapProgress.value ?: 0.0f
            val state = BootstrapInstaller().state.value

            when {
                progress >= 0 && progress < 100 -> {
                    // Downloading
                    ProgressBar(
                        style = ProgressBarStyle.Horizontal,
                        value = progress,
                        max = 100,
                        modifier = Modifier.fillWidth(1f),
                        content = {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${progress.floor()}%",
                                    style = typography.body1,
                                    color = UITheme.materialGreen500
                                )
                                Text(
                                    text = "MB downloading",
                                    style = typography.body1
                                )
                            }
                        }
                    )
                }
                state == "extracting" -> {
                    CircularProgressIndicator(
                        modifier = Modifier.fillMaxWidth(1f)
                    )
                }
                state == "done" -> {
                    Text(
                        text = "Bootstrap ready!",
                        style = typography.body1,
                        color = UITheme.materialGreen500,
                        modifier = Modifier.padding(top = 16.dp)
                    )

                    Button(
                        onClick = {
                            navController?.navigate("terminal") }
                    ) {
                        Text("Start Terminal")
                    }
                }
                state == "error" -> {
                    Text(
                        text = "Bootstrap failed. Please try again.",
                        style = typography.body1,
                        color = UITheme.materialRed500 // Will need to add this
                    )
                    Button(onClick = { /* retry */ }) {
                        Text("Retry")
                    }
                }
                state == "already_done" -> {
                    Text(
                        text = "Welcome back!",
                        style = typography.body1,
                        modifier = Modifier.padding(top = 16.dp)
                    )

                    Button(onClick = {
                        navController?.navigate("terminal")
                    }) {
                        Text("Start Terminal")
                    }
                }
                else -> {
                    Text(text = "Loading...")
                }
            }
        }
    }
}