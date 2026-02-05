package com.bletalk

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.bletalk.ble.PeerInfo
import com.bletalk.ui.active.ActiveCallScreen
import com.bletalk.ui.active.ActiveCallViewModel
import com.bletalk.ui.discovery.DiscoveryScreen
import com.bletalk.ui.discovery.DiscoveryViewModel
import com.bletalk.ui.group.GroupScreen
import com.bletalk.ui.group.GroupViewModel
import com.bletalk.ui.theme.BleTalkTheme
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as BleTalkApp
        app.wifiDirectManager.registerReceiver()

        setContent {
            BleTalkTheme {
                BleTalkNavigation()
            }
        }
    }

    override fun onDestroy() {
        (application as BleTalkApp).wifiDirectManager.unregisterReceiver()
        super.onDestroy()
    }
}

sealed class Screen {
    data object Discovery : Screen()
    data class Group(val hubAddress: String?, val selfName: String) : Screen()
    data object ActiveCall : Screen()
}

@Composable
fun BleTalkNavigation() {
    var currentScreen by remember { mutableStateOf<Screen>(Screen.Discovery) }

    when (val screen = currentScreen) {
        is Screen.Discovery -> {
            val vm: DiscoveryViewModel = viewModel()
            DiscoveryScreen(
                viewModel = vm,
                onCreateGroup = {
                    currentScreen = Screen.Group(
                        hubAddress = null,
                        selfName = vm.state.value.deviceName
                    )
                },
                onJoinGroup = { peer ->
                    currentScreen = Screen.Group(
                        hubAddress = peer.address,
                        selfName = vm.state.value.deviceName
                    )
                }
            )
        }

        is Screen.Group -> {
            val vm: GroupViewModel = viewModel()

            // Trigger group creation or joining (Unit key = runs once on enter)
            androidx.compose.runtime.LaunchedEffect(Unit) {
                if (screen.hubAddress == null) {
                    vm.createGroup(screen.selfName)
                } else {
                    vm.joinGroup(screen.hubAddress, screen.selfName)
                }
            }

            GroupScreen(
                viewModel = vm,
                onStartCall = {
                    currentScreen = Screen.ActiveCall
                },
                onLeave = {
                    currentScreen = Screen.Discovery
                }
            )
        }

        is Screen.ActiveCall -> {
            val vm: ActiveCallViewModel = viewModel()

            androidx.compose.runtime.LaunchedEffect(Unit) {
                vm.startCall()
            }

            ActiveCallScreen(
                viewModel = vm,
                onCallEnded = {
                    currentScreen = Screen.Discovery
                }
            )
        }
    }
}
