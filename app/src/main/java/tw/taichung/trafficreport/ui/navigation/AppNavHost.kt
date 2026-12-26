package tw.taichung.trafficreport.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import tw.taichung.trafficreport.SharedVideo
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.ui.components.UpdateDialog
import tw.taichung.trafficreport.ui.screens.CaseEditorScreen
import tw.taichung.trafficreport.ui.screens.HomeScreen
import tw.taichung.trafficreport.ui.screens.PortalWebViewScreen
import tw.taichung.trafficreport.ui.screens.SettingsScreen
import tw.taichung.trafficreport.ui.viewmodel.CaseListViewModel
import tw.taichung.trafficreport.ui.viewmodel.EditorViewModel
import tw.taichung.trafficreport.ui.viewmodel.SettingsViewModel
import tw.taichung.trafficreport.ui.viewmodel.UpdateViewModel

@Composable
fun AppNavHost(
    app: TrafficReportApp,
    sharedVideo: SharedVideo? = null,
    onSharedVideoHandled: () -> Unit = {}
) {
    val navController = rememberNavController()
    val listViewModel: CaseListViewModel = viewModel(factory = CaseListViewModel.Factory(app))
    val updateViewModel: UpdateViewModel = viewModel(factory = UpdateViewModel.Factory(app))
    val updateState by updateViewModel.uiState.collectAsState()

    // Automatically check GitHub Releases on app startup (respects 6h throttle & user preference)
    LaunchedEffect(Unit) {
        updateViewModel.checkOnStartupIfDue()
    }

    // Copy temporary ACTION_SEND video into app-private storage and jump straight into editor
    LaunchedEffect(sharedVideo) {
        if (sharedVideo != null) {
            listViewModel.createCaseFromVideo(
                videoUri = sharedVideo.uri,
                extraVideoUris = sharedVideo.extraUris,
                isTemporaryShare = true,
                moment = sharedVideo.moment
            ) { newId ->
                onSharedVideoHandled()
                navController.navigate("editor/$newId")
            }
        }
    }

    NavHost(navController = navController, startDestination = "home") {
        composable("home") {
            HomeScreen(
                viewModel = listViewModel,
                updateState = updateState,
                onOpenUpdateDialog = { updateViewModel.openUpdateDialog() },
                onOpenCase = { id -> navController.navigate("editor/$id") },
                onOpenSettings = { navController.navigate("settings") }
            )
        }

        composable(
            route = "editor/{caseId}",
            arguments = listOf(navArgument("caseId") { type = NavType.LongType })
        ) { entry ->
            val caseId = entry.arguments?.getLong("caseId") ?: 0L
            val editorVm: EditorViewModel = viewModel(
                key = "editor_$caseId",
                factory = EditorViewModel.Factory(app, caseId)
            )
            CaseEditorScreen(
                viewModel = editorVm,
                onBack = { navController.popBackStack() },
                onOpenPortal = { id -> navController.navigate("portal/$id") }
            )
        }

        composable(
            route = "portal/{caseId}",
            arguments = listOf(navArgument("caseId") { type = NavType.LongType })
        ) { entry ->
            val caseId = entry.arguments?.getLong("caseId") ?: 0L
            PortalWebViewScreen(
                app = app,
                caseId = caseId,
                onBack = { navController.popBackStack() }
            )
        }

        composable("settings") {
            val settingsVm: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory(app))
            SettingsScreen(
                viewModel = settingsVm,
                updateViewModel = updateViewModel,
                onBack = { navController.popBackStack() }
            )
        }
    }

    // Shared GitHub Release update dialog
    UpdateDialog(state = updateState, viewModel = updateViewModel)
}
