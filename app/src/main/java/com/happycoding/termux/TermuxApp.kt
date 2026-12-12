package com.happycoding.termux

import android.app.Application
import android.content.Context
import com.happycoding.termux.core.BootstrapInstaller
import com.happycoding.termux.core.TerminalSessionManager
import com.happycoding.termux.viewmodel.TermuxViewModel
import com.happycoding.termux.navigation.NavHostBuilder
import com.happycoding.termux.ui.theme.ThemeKt
import kotlinx.coroutines.flow.Flow

class TermuxApp : Application() {

    override fun onCreate() {
        super.onCreate()
        
        // Initialize Bootstrap Installer (first launch or check if needed)
        BootstrapInstaller.install(this)
        
        // Initialize Terminal Session Manager
        TerminalSessionManager.init(this)
        
        // Initialize ViewModel
        TermuxViewModel.init(this)
    }
}