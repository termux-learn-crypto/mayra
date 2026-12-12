package com.happycoding.termux.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.happycoding.termux.core.BootstrapInstaller
import com.happycoding.termux.core.TerminalSessionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.happycoding.termux.ui.theme.Theme

class TermuxViewModel(application: android.content.Application) :
    ViewModel() {

    private val _bootstrapProgress = MutableStateFlow(0.0f)
    val bootstrapProgress: StateFlow<Float> = _bootstrapProgress.asStateFlow()

    private val _terminalSession = MutableStateFlow<String>("initializing")
    val terminalSession: StateFlow<String> = _terminalSession.asStateFlow()

    initViewModelScope {
        // Initialize Bootstrap Installer
        BootstrapInstaller.install(application)

        // Initialize Terminal Session Manager
        TerminalSessionManager.init(application)

        // Start bootstrap process
        launch {
            BootstrapInstaller.monitorProgress(application) { progress ->
                _bootstrapProgress.value = progress
            }
        }
    }

    fun startTerminalSession() {
        _terminalSession.value = "starting"
        // Terminal session will be managed by TerminalSessionManager
    }

    fun changeTheme(isDark: Boolean) {
        Theme.setDarkMode(isDark)
    }
}