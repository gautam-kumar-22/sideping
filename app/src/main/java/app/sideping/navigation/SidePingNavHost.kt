package app.sideping.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.settings.SettingsRepository
import app.sideping.feature.blocked.BlockedScreen
import app.sideping.feature.chat.ChatScreen
import app.sideping.feature.groups.GroupChatScreen
import app.sideping.feature.groups.GroupInfoScreen
import app.sideping.feature.groups.NewGroupScreen
import app.sideping.feature.home.HomeScreen
import app.sideping.feature.network.NetworkExplorerScreen
import app.sideping.feature.onboarding.OnboardingScreen
import app.sideping.feature.sos.SosScreen
import app.sideping.feature.verify.VerifyScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val VERIFY = "verify/{fingerprint}"
    fun verify(fingerprint: String) = "verify/$fingerprint"
    const val CHAT = "chat/{fingerprint}"
    const val NETWORK = "network"
    const val NEW_GROUP = "newgroup"
    const val SOS = "sos"
    const val GROUP = "group/{groupId}"
    const val GROUP_INFO = "group/{groupId}/info"
    fun group(id: String) = "group/$id"
    fun groupInfo(id: String) = "group/$id/info"
    const val BLOCKED = "blocked"
    fun chat(fingerprint: String) = "chat/$fingerprint"
}

sealed interface StartDestination {
    data object Loading : StartDestination
    data class Ready(val route: String) : StartDestination
}

@HiltViewModel
class StartViewModel @Inject constructor(
    settings: SettingsRepository,
    identity: IdentityRepository,
    val deepLinks: DeepLinks,
) : ViewModel() {
    val start: StateFlow<StartDestination> =
        combine(settings.settings, identity.observeLocalIdentity()) { s, id ->
            // Both are required: a completed flag without an identity (e.g. data cleared
            // mid-way) sends the user back through onboarding.
            val route = if (s.onboardingComplete && id != null) Routes.HOME else Routes.ONBOARDING
            StartDestination.Ready(route)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StartDestination.Loading)
}

@Composable
fun SidePingNavHost(startViewModel: StartViewModel = hiltViewModel()) {
    val start by startViewModel.start.collectAsStateWithLifecycle()
    // Pin the first resolved route: later emissions (e.g. onboarding completing) are handled
    // by navigate(), and changing startDestination would rebuild the graph.
    var initialRoute by rememberSaveable { mutableStateOf<String?>(null) }
    (start as? StartDestination.Ready)?.let { if (initialRoute == null) initialRoute = it.route }

    when (val route = initialRoute) {
        null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        else -> {
            val navController = rememberNavController()
            val pendingChat by startViewModel.deepLinks.pendingChat.collectAsStateWithLifecycle()
            LaunchedEffect(pendingChat, route) {
                val peer = pendingChat ?: return@LaunchedEffect
                if (route == Routes.HOME) navController.navigate(peer) { launchSingleTop = true }
                startViewModel.deepLinks.pendingChat.value = null
            }
            NavHost(navController = navController, startDestination = route) {
                composable(Routes.ONBOARDING) {
                    OnboardingScreen(onFinished = {
                        navController.navigate(Routes.HOME) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                        }
                    })
                }
                composable(Routes.HOME) {
                    HomeScreen(
                        onOpenBlocked = { navController.navigate(Routes.BLOCKED) },
                        onVerify = { navController.navigate(Routes.verify(it)) },
                        onOpenChat = { navController.navigate(Routes.chat(it)) },
                        onOpenNetwork = { navController.navigate(Routes.NETWORK) },
                        onOpenGroup = { navController.navigate(Routes.group(it)) },
                        onNewGroup = { navController.navigate(Routes.NEW_GROUP) },
                        onOpenSos = { navController.navigate(Routes.SOS) { launchSingleTop = true } },
                    )
                }
                composable(Routes.SOS) {
                    SosScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.NEW_GROUP) {
                    NewGroupScreen(
                        onBack = { navController.popBackStack() },
                        onCreated = { id ->
                            navController.navigate(Routes.group(id)) { popUpTo(Routes.NEW_GROUP) { inclusive = true } }
                        },
                    )
                }
                composable(Routes.GROUP) { entry ->
                    GroupChatScreen(
                        onBack = { navController.popBackStack() },
                        onInfo = { navController.navigate(Routes.groupInfo(entry.arguments?.getString("groupId").orEmpty())) },
                    )
                }
                composable(Routes.GROUP_INFO) {
                    GroupInfoScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.NETWORK) {
                    NetworkExplorerScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.BLOCKED) {
                    BlockedScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.CHAT) {
                    ChatScreen(
                        onBack = { navController.popBackStack() },
                        onVerify = { navController.navigate(Routes.verify(it)) },
                    )
                }
                composable(Routes.VERIFY) {
                    VerifyScreen(onBack = { navController.popBackStack() })
                }
            }
        }
    }
}
