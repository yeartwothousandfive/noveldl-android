package com.noveldl.app.ui.navigation

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.noveldl.app.core.download.DownloadQueueManager
import com.noveldl.app.ui.browse.BrowseScreen
import com.noveldl.app.ui.logs.LogsScreen
import com.noveldl.app.ui.novel.NovelDetailScreen
import com.noveldl.app.ui.plugins.PluginsScreen
import com.noveldl.app.ui.queue.QueueScreen
import com.noveldl.app.ui.settings.SettingsScreen
import com.noveldl.app.ui.source.SourceCatalogScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

enum class TopLevelDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
) {
    BROWSE(route = "browse", label = "Browse", icon = Icons.Rounded.Explore),
    QUEUE(route = "queue", label = "Queue", icon = Icons.Rounded.Download),
    PLUGINS(route = "plugins", label = "Plugins", icon = Icons.Rounded.Extension),
    SETTINGS(route = "settings", label = "Settings", icon = Icons.Rounded.Settings),
}

private object DetailRoutes {
    const val SOURCE_CATALOG = "source/{pluginId}"
    const val NOVEL_DETAIL = "novel/{pluginId}?path={path}&name={name}&cover={cover}"
    const val LOGS = "logs"

    fun sourceCatalog(pluginId: String): String =
        "source/${Uri.encode(pluginId)}"

    fun novelDetail(
        pluginId: String,
        novelPath: String,
        name: String = "",
        cover: String? = null,
    ): String =
        "novel/${Uri.encode(pluginId)}" +
            "?path=${Uri.encode(novelPath)}" +
            "&name=${Uri.encode(name)}" +
            "&cover=${Uri.encode(cover.orEmpty())}"
}

@HiltViewModel
class NavBadgeViewModel @Inject constructor(
    downloadQueueManager: DownloadQueueManager,
) : ViewModel() {
    val activeDownloadCount: StateFlow<Int> = downloadQueueManager.observeActiveJobCount()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0,
        )
}

@Composable
fun NovelDlApp(
    openQueueTrigger: Int = 0,
    badgeViewModel: NavBadgeViewModel = hiltViewModel(),
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val activeDownloads by badgeViewModel.activeDownloadCount.collectAsStateWithLifecycle()
    val topLevelRoutes = TopLevelDestination.entries.mapTo(HashSet()) { it.route }
    val showBottomBar = currentDestination?.route in topLevelRoutes || currentDestination == null

    fun navigateToTopLevel(destination: TopLevelDestination) {
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(openQueueTrigger) {
        if (openQueueTrigger > 0) {
            navigateToTopLevel(TopLevelDestination.QUEUE)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    TopLevelDestination.entries.forEach { destination ->
                        val selected = currentDestination?.hierarchy?.any {
                            it.route == destination.route
                        } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = { navigateToTopLevel(destination) },
                            icon = {
                                if (destination == TopLevelDestination.QUEUE && activeDownloads > 0) {
                                    BadgedBox(
                                        badge = {
                                            Badge {
                                                Text(
                                                    if (activeDownloads > 99) "99+" else activeDownloads.toString(),
                                                )
                                            }
                                        },
                                    ) {
                                        Icon(
                                            imageVector = destination.icon,
                                            contentDescription = destination.label,
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = destination.icon,
                                        contentDescription = destination.label,
                                    )
                                }
                            },
                            label = { Text(destination.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopLevelDestination.BROWSE.route,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            composable(TopLevelDestination.BROWSE.route) {
                BrowseScreen(
                    onNavigateToPlugins = {
                        navigateToTopLevel(TopLevelDestination.PLUGINS)
                    },
                    onOpenSource = { pluginId ->
                        navController.navigate(DetailRoutes.sourceCatalog(pluginId))
                    },
                    onOpenNovel = { pluginId, novelPath, name, cover ->
                        navController.navigate(
                            DetailRoutes.novelDetail(
                                pluginId = pluginId,
                                novelPath = novelPath,
                                name = name,
                                cover = cover,
                            ),
                        )
                    },
                )
            }

            composable(
                route = DetailRoutes.SOURCE_CATALOG,
                arguments = listOf(
                    navArgument("pluginId") { type = NavType.StringType },
                ),
            ) {
                SourceCatalogScreen(
                    onBack = { navController.popBackStack() },
                    onOpenNovel = { pluginId, novelPath, name, cover ->
                        navController.navigate(
                            DetailRoutes.novelDetail(
                                pluginId = pluginId,
                                novelPath = novelPath,
                                name = name,
                                cover = cover,
                            ),
                        )
                    },
                )
            }

            composable(
                route = DetailRoutes.NOVEL_DETAIL,
                arguments = listOf(
                    navArgument("pluginId") { type = NavType.StringType },
                    navArgument("path") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("name") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("cover") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                ),
            ) {
                NovelDetailScreen(
                    onBack = { navController.popBackStack() },
                    onNavigateToQueue = {
                        navigateToTopLevel(TopLevelDestination.QUEUE)
                    },
                )
            }

            composable(TopLevelDestination.QUEUE.route) {
                QueueScreen(
                    onOpenLogs = { navController.navigate(DetailRoutes.LOGS) },
                )
            }
            composable(TopLevelDestination.PLUGINS.route) {
                PluginsScreen()
            }
            composable(TopLevelDestination.SETTINGS.route) {
                SettingsScreen(
                    onOpenLogs = { navController.navigate(DetailRoutes.LOGS) },
                )
            }
            composable(DetailRoutes.LOGS) {
                LogsScreen(
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
