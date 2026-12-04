package ai.mayra

import androidx.compose.runtime.Composable
import ai.mayra.ui.chat.ChatScreen
import ai.mayra.ui.chat.ChatViewModel

@Composable
fun MainNavigation(viewModel: ChatViewModel? = null) {
    if (viewModel != null) {
        ChatScreen(viewModel = viewModel)
    } else {
        ChatScreen()
    }
}
