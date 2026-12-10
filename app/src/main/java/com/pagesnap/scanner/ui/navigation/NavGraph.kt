package com.pagesnap.scanner.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.pagesnap.scanner.AppContainer
import com.pagesnap.scanner.core.data.model.ScanMode
import com.pagesnap.scanner.core.storage.DocumentImportHelper
import com.pagesnap.scanner.feature.editor.PageEditorScreen
import com.pagesnap.scanner.feature.export.ExportScreen
import com.pagesnap.scanner.feature.home.HomeScreen
import com.pagesnap.scanner.feature.review.ReviewScreen
import com.pagesnap.scanner.feature.scanner.CameraScannerScreen
import com.pagesnap.scanner.feature.settings.SettingsScreen
import com.pagesnap.scanner.ui.theme.AppThemeMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Routes {
    const val HOME = "home"
    const val SCAN = "scan/{docId}/{mode}"
    const val REPLACE_SCAN = "replace_scan/{docId}/{pageId}/{mode}"
    const val REVIEW = "review/{docId}"
    const val EDITOR = "editor/{pageId}"
    const val EXPORT = "export/{docId}"
    const val SETTINGS = "settings"

    fun scan(docId: String, mode: ScanMode) = "scan/$docId/${mode.name}"
    fun replaceScan(docId: String, pageId: String, mode: ScanMode) = "replace_scan/$docId/$pageId/${mode.name}"
    fun review(docId: String) = "review/$docId"
    fun editor(pageId: String) = "editor/$pageId"
    fun export(docId: String) = "export/$docId"
}

@Composable
fun PageSnapNavHost(
    container: AppContainer,
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    onThemeModeChange: (AppThemeMode) -> Unit = {},
    incomingSharedUris: List<Uri> = emptyList(),
    onConsumeSharedUris: () -> Unit = {}
) {
    val navController = rememberNavController()
    val context = LocalContext.current

    // Handle "Share to PageSnap" from WhatsApp, Files, Gallery, or Gmail seamlessly
    LaunchedEffect(incomingSharedUris) {
        if (incomingSharedUris.isEmpty()) return@LaunchedEffect
        val urisToImport = incomingSharedUris.toList()
        onConsumeSharedUris()
        var createdDocId: String? = null
        try {
            val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
            val firstName = DocumentImportHelper.resolveDisplayName(context, urisToImport.first())
            val title = DocumentImportHelper.cleanTitleFromFileName(
                fileName = if (urisToImport.size == 1) firstName else null,
                fallback = "Shared $stamp"
            )
            val doc = container.documentRepository.createDraftDocument(title)
            createdDocId = doc.id
            val count = DocumentImportHelper.importUrisIntoDocument(
                context = context,
                repository = container.documentRepository,
                documentId = doc.id,
                uris = urisToImport
            )
            if (count > 0) {
                navController.navigate(Routes.review(doc.id)) {
                    popUpTo(Routes.HOME) { inclusive = false }
                }
            } else {
                container.documentRepository.deleteDocument(doc.id)
            }
        } catch (_: Exception) {
            createdDocId?.let { id ->
                runCatching {
                    if (container.documentRepository.getPages(id).isEmpty()) {
                        container.documentRepository.deleteDocument(id)
                    }
                }
            }
        }
    }

    NavHost(navController = navController, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                repository = container.documentRepository,
                exportManager = container.exportManager,
                dispatchers = container.dispatchers,
                onStartScan = { docId, mode ->
                    navController.navigate(Routes.scan(docId, mode))
                },
                onOpenDocument = { docId ->
                    navController.navigate(Routes.review(docId))
                },
                onOpenSettings = {
                    navController.navigate(Routes.SETTINGS)
                }
            )
        }

        composable(
            route = Routes.SCAN,
            arguments = listOf(
                navArgument("docId") { type = NavType.StringType },
                navArgument("mode") { type = NavType.StringType }
            )
        ) { entry ->
            val docId = entry.arguments?.getString("docId").orEmpty()
            val modeName = entry.arguments?.getString("mode") ?: ScanMode.SINGLE_PAGE.name
            val mode = runCatching { ScanMode.valueOf(modeName) }.getOrDefault(ScanMode.SINGLE_PAGE)
            CameraScannerScreen(
                documentId = docId,
                initialMode = mode,
                repository = container.documentRepository,
                onBack = { navController.popBackStack() },
                onFinishToReview = { id ->
                    navController.navigate(Routes.review(id)) {
                        popUpTo(Routes.HOME) { inclusive = false }
                    }
                }
            )
        }

        composable(
            route = Routes.REPLACE_SCAN,
            arguments = listOf(
                navArgument("docId") { type = NavType.StringType },
                navArgument("pageId") { type = NavType.StringType },
                navArgument("mode") { type = NavType.StringType }
            )
        ) { entry ->
            val docId = entry.arguments?.getString("docId").orEmpty()
            val pageId = entry.arguments?.getString("pageId").orEmpty()
            val modeName = entry.arguments?.getString("mode") ?: ScanMode.SINGLE_PAGE.name
            val mode = runCatching { ScanMode.valueOf(modeName) }.getOrDefault(ScanMode.SINGLE_PAGE)
            CameraScannerScreen(
                documentId = docId,
                initialMode = mode,
                repository = container.documentRepository,
                onBack = { navController.popBackStack() },
                onFinishToReview = { navController.popBackStack() },
                replacePageId = pageId,
                onPageReplaced = { navController.popBackStack() }
            )
        }

        composable(
            route = Routes.REVIEW,
            arguments = listOf(navArgument("docId") { type = NavType.StringType })
        ) { entry ->
            val docId = entry.arguments?.getString("docId").orEmpty()
            ReviewScreen(
                documentId = docId,
                repository = container.documentRepository,
                pipeline = container.pageProcessingPipeline,
                ocrPipeline = container.ocrPipeline,
                exportManager = container.exportManager,
                dispatchers = container.dispatchers,
                onBack = { navController.popBackStack() },
                onScanMorePages = { id, mode -> navController.navigate(Routes.scan(id, mode)) },
                onOpenPageEditor = { pageId -> navController.navigate(Routes.editor(pageId)) },
                onOpenExport = { id -> navController.navigate(Routes.export(id)) }
            )
        }

        composable(
            route = Routes.EDITOR,
            arguments = listOf(navArgument("pageId") { type = NavType.StringType })
        ) { entry ->
            val pageId = entry.arguments?.getString("pageId").orEmpty()
            PageEditorScreen(
                pageId = pageId,
                repository = container.documentRepository,
                pipeline = container.pageProcessingPipeline,
                ocrPipeline = container.ocrPipeline,
                dispatchers = container.dispatchers,
                onBack = { navController.popBackStack() },
                onRetakeWithCamera = { docId, targetPageId, mode ->
                    navController.navigate(Routes.replaceScan(docId, targetPageId, mode))
                }
            )
        }

        composable(
            route = Routes.EXPORT,
            arguments = listOf(navArgument("docId") { type = NavType.StringType })
        ) { entry ->
            val docId = entry.arguments?.getString("docId").orEmpty()
            ExportScreen(
                documentId = docId,
                repository = container.documentRepository,
                exportManager = container.exportManager,
                ocrPipeline = container.ocrPipeline,
                dispatchers = container.dispatchers,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.SETTINGS) {
            SettingsScreen(
                storage = container.storage,
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
