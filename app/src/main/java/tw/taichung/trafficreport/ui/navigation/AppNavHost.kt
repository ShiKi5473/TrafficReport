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
import tw.taichung.trafficreport.SharedVideos
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.ui.components.ImportDialog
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
    sharedVideos: SharedVideos? = null,
    onSharedVideosHandled: () -> Unit = {}
) {
    val navController = rememberNavController()
    val listViewModel: CaseListViewModel = viewModel(factory = CaseListViewModel.Factory(app))
    val updateViewModel: UpdateViewModel = viewModel(factory = UpdateViewModel.Factory(app))
    val updateState by updateViewModel.uiState.collectAsState()
    val importState by listViewModel.importState.collectAsState()

    // Automatically check GitHub Releases on app startup (respects 6h throttle & user preference)
    LaunchedEffect(Unit) {
        updateViewModel.checkOnStartupIfDue()
    }

    // Copy shared videos into app-private storage, then jump straight into the editor
    LaunchedEffect(sharedVideos) {
        if (sharedVideos != null) {
            listViewModel.importSharedVideos(sharedVideos)
            onSharedVideosHandled()
        }
    }
    LaunchedEffect(importState.finishedCaseId) {
        importState.finishedCaseId?.let { newId ->
            navController.navigate("editor/$newId")
            listViewModel.onImportedCaseOpened()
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

    ImportDialog(
        state = importState,
        onCancel = { listViewModel.cancelImport() },
        onDismissNotice = { listViewModel.dismissImportNotice() }
    )

    // Shared GitHub Release update dialog
    UpdateDialog(state = updateState, viewModel = updateViewModel)
}
