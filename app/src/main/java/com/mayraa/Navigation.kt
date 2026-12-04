package com.mayraa

import androidx.compose.runtime.Composable
import com.mayraa.ui.chat.ChatScreen
import com.mayraa.ui.chat.ChatViewModel

@Composable
fun MainNavigation(viewModel: ChatViewModel? = null) {
    if (viewModel != null) {
        ChatScreen(viewModel = viewModel)
    } else {
        ChatScreen()
    }
}
