package com.motionai.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.viewmodel.compose.viewModel
import com.motionai.app.ui.AuthScreen
import com.motionai.app.ui.ChatScreen
import com.motionai.app.ui.MotionTheme
import com.motionai.app.ui.SettingsScreen
import com.motionai.app.data.Prefs
import com.motionai.app.vm.AuthViewModel
import com.motionai.app.vm.ChatViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val themeMode by remember { Prefs(applicationContext).theme }.collectAsState(initial = "system")
            MotionTheme(themeMode) {
                val auth: AuthViewModel = viewModel()
                val user by auth.user.collectAsState()
                val u = user
                if (u == null) AuthScreen(auth)
                else {
                    // key by uid so a different account never sees another account's state
                    val chat: ChatViewModel = viewModel(key = u.uid)
                    var settings by remember { mutableStateOf(false) }
                    if (settings) {
                        BackHandler { settings = false }
                        SettingsScreen(chat, onBack = { settings = false }, onSignOut = { settings = false; auth.signOut() })
                    } else ChatScreen(chat, onSettings = { settings = true })
                }
            }
        }
    }
}
