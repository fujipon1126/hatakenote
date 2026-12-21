package com.example.hatakenote

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.hatakenote.core.data.worker.ReminderNotificationWorker
import com.example.hatakenote.feature.auth.navigation.LoginRoute
import com.example.hatakenote.feature.crop.navigation.CropListRoute
import com.example.hatakenote.feature.farm.navigation.FarmSelectRoute
import com.example.hatakenote.feature.fertilizer.navigation.FertilizerListRoute
import com.example.hatakenote.feature.home.navigation.HomeRoute
import com.example.hatakenote.feature.planting.navigation.PlantingRoute
import com.example.hatakenote.feature.plot.navigation.PlotDetailRoute
import com.example.hatakenote.feature.worklog.navigation.WorkLogRoute
import com.example.hatakenote.navigation.HatakeNoteNavHost
import com.example.hatakenote.navigation.TopLevelDestination

@Composable
fun HatakeNoteApp(
    viewModel: MainViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    // Handle authentication state navigation
    LaunchedEffect(uiState) {
        when (uiState) {
            MainUiState.NotLoggedIn -> {
                if (currentDestination?.hasRoute<LoginRoute>() != true) {
                    navController.navigate(LoginRoute) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            }
            MainUiState.NoFarmSelected -> {
                if (currentDestination?.hasRoute<FarmSelectRoute>() != true &&
                    currentDestination?.hasRoute<LoginRoute>() != true
                ) {
                    navController.navigate(FarmSelectRoute) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            }
            MainUiState.Ready -> {
                if (currentDestination?.hasRoute<LoginRoute>() == true ||
                    currentDestination?.hasRoute<FarmSelectRoute>() == true
                ) {
                    navController.navigate(HomeRoute) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            }
            MainUiState.Loading -> { /* Do nothing while loading */ }
        }
    }

    // Show loading indicator while determining auth state
    if (uiState == MainUiState.Loading) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        return
    }

    if (uiState == MainUiState.Ready) {
        NotificationPermissionEffect()
    }

    // Determine if bottom navigation should be shown
    val shouldShowBottomBar = currentDestination?.let { destination ->
        // Hide bottom bar on login, farm select, and detail screens
        !destination.hasRoute<LoginRoute>() &&
            !destination.hasRoute<FarmSelectRoute>() &&
            !destination.hasRoute<PlotDetailRoute>() &&
            !destination.hasRoute<PlantingRoute>() &&
            !destination.hasRoute<WorkLogRoute>() &&
            !destination.hasRoute<CropListRoute>() &&
            !destination.hasRoute<FertilizerListRoute>()
    } ?: true

    Scaffold(
        bottomBar = {
            if (shouldShowBottomBar) {
                HatakeNoteBottomBar(
                    destinations = TopLevelDestination.entries,
                    currentDestination = currentDestination,
                    onNavigateToDestination = { destination ->
                        navController.navigate(destination.route) {
                            // Pop up to the start destination of the graph to
                            // avoid building up a large stack of destinations
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            // Avoid multiple copies of the same destination when
                            // reselecting the same item
                            launchSingleTop = true
                            // Restore state when reselecting a previously selected item
                            restoreState = true
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        HatakeNoteNavHost(
            navController = navController,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            startDestination = HomeRoute,
            webClientId = BuildConfig.FIREBASE_WEB_CLIENT_ID,
        )
    }
}

/**
 * リマインダー通知のため、Android 13以降で通知の許可を求める。
 */
@Composable
private fun NotificationPermissionEffect() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            // 許可された時点で通知対象があればすぐ通知する
            ReminderNotificationWorker.runOnce(context.applicationContext)
        }
    }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun HatakeNoteBottomBar(
    destinations: List<TopLevelDestination>,
    currentDestination: androidx.navigation.NavDestination?,
    onNavigateToDestination: (TopLevelDestination) -> Unit,
) {
    NavigationBar {
        destinations.forEach { destination ->
            val selected = currentDestination?.hierarchy?.any {
                it.hasRoute(destination.route::class)
            } == true

            NavigationBarItem(
                selected = selected,
                onClick = { onNavigateToDestination(destination) },
                icon = {
                    Icon(
                        imageVector = if (selected) {
                            destination.selectedIcon
                        } else {
                            destination.unselectedIcon
                        },
                        contentDescription = destination.label,
                    )
                },
                label = { Text(destination.label) },
            )
        }
    }
}
