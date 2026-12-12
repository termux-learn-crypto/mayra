package com.happycoding.termux.navigation

import androidx.activity.compose.NavHost
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.navigation.compose.NavController
import androidx.compose.runtime.rememberNavController
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.happycoding.termux.NavDestination
import com.happycoding.termux.ui.screens.FileManagerScreen
import com.happycoding.termux.ui.screens.SettingsScreen
import com.happycoding.termux.ui.screens.SplashScreen
import com.happycoding.termux.ui.screens.TerminalScreen
import com.happycoding.termux.viewmodel.TermuxViewModel

object NavDestination {
    val Splash by navDestination()
    val Terminal by navDestination()
    val Settings by navDestination()
    val FileManager by navDestination()
}

fun NavHostBuilder.buildGraph(navController: NavController) {
    NavHost(
        startDestination = NavDestination.Splash.route,
        modifier = Modifier.fillMaxSize(),
        navController = navController
    ) {
        SplashScreen(navController = navController)
            .route(NavDestination.Splash.route)

        TerminalScreen(navController = navController)
            .route(NavDestination.Terminal.route)

        SettingsScreen(navController = navController)
            .route(NavDestination.Settings.route)

        FileManagerScreen(navController = navController)
            .route(NavDestination.FileManager.route)
    }
}