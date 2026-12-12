package com.happycoding.termux

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.getRow
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.setContent
import androidx.compose.ui.unit.dp
import com.happycoding.termux.core.TermuxApp
import com.happycoding.termux.navigation.NavGraph
import com.happycoding.termux.viewmodel.TermuxViewModel

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // Apply the app theme
            Theme {}

            // Build the navigation graph
            NavHostBuilder(this, navController = rememberNavController()) {
                NavGraph.buildGraph(this)
            }
        }
    }
}