package com.pagesnap.scanner.feature.review

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.model.ScanMode
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.ocr.OcrPipeline
import com.pagesnap.scanner.core.vision.PageProcessingPipeline
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(
    documentId: String,
    repository: DocumentRepository,
    pipeline: PageProcessingPipeline,
    ocrPipeline: OcrPipeline,
    dispatchers: DispatcherProvider,
    onBack: () -> Unit,
    onScanMorePages: (String, ScanMode) -> Unit,
    onOpenPageEditor: (String) -> Unit,
    onOpenExport: (String) -> Unit
) {
    val document by repository.observeDocument(documentId).collectAsState(initial = null)
    val pages by repository.observePages(documentId).collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHost = remember { SnackbarHostState() }

    var isProcessingBatch by remember { mutableStateOf(false) }
    var isRunningOcr by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameInput by remember { mutableStateOf("") }
    var pendingDeletePage by remember { mutableStateOf<Page?>(null) }

    LaunchedEffect(documentId, pages.size) {
        val hasPending = pages.any { it.processingStatus == ProcessingStage.CAPTURED }
        if (hasPending && !isProcessingBatch) {
            isProcessingBatch = true
            try {
                pipeline.processPendingPagesForDocument(documentId)
            } finally {
                isProcessingBatch = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                for (uri in uris) {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        repository.importOriginalPage(documentId, stream)
                    }
                }
            } catch (e: Exception) {
                snackbarHost.showSnackbar(e.message ?: "Import failed.")
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(document?.title ?: "Review Document") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        renameInput = document?.title.orEmpty()
                        showRenameDialog = true
                    }) {
                        Icon(Icons.Default.Edit, contentDescription = "Rename document")
                    }
                    IconButton(onClick = {
                        scope.launch {
                            val blocks = repository.getOcrBlocksForDocument(documentId)
                            if (blocks.isEmpty()) {
                                snackbarHost.showSnackbar("Run OCR first to copy recognized text.")
                            } else {
                                val text = blocks.joinToString("\n\n") { it.text }
                                clipboard.setText(AnnotatedString(text))
                                snackbarHost.showSnackbar("Copied text from ${blocks.size} block(s).")
                            }
                        }
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy all recognized text")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHost) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (isProcessingBatch || isRunningOcr) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onScanMorePages(documentId, ScanMode.SINGLE_PAGE) },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Scan")
                }

                OutlinedButton(
                    onClick = { importLauncher.launch("image/*") },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        if (isRunningOcr || pages.isEmpty()) return@FilledTonalButton
                        scope.launch {
                            isRunningOcr = true
                            try {
                                val done = ocrPipeline.recognizeDocument(documentId)
                                snackbarHost.showSnackbar("OCR finished on $done/${pages.size} page(s).")
                            } catch (e: Exception) {
                                snackbarHost.showSnackbar("OCR failed — you can retry anytime.")
                            } finally {
                                isRunningOcr = false
                            }
                        }
                    },
                    enabled = pages.isNotEmpty() && !isRunningOcr,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(Icons.Default.DocumentScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isRunningOcr) "Reading..." else "Run OCR")
                }

                Button(
                    onClick = { onOpenExport(documentId) },
                    enabled = pages.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Export (${pages.size})")
                }
            }

            if (pages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No pages yet. Tap Scan or Import to add pages.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(pages, key = { _, p -> p.id }) { idx, page ->
                        PageThumbnailCard(
                            page = page,
                            canMoveLeft = idx > 0,
                            canMoveRight = idx < pages.lastIndex,
                            dispatchers = dispatchers,
                            onClick = { onOpenPageEditor(page.id) },
                            onMoveLeft = {
                                val ids = pages.map { it.id }.toMutableList()
                                val tmp = ids[idx - 1]; ids[idx - 1] = ids[idx]; ids[idx] = tmp
                                scope.launch { repository.reorderPages(documentId, ids) }
                            },
                            onMoveRight = {
                                val ids = pages.map { it.id }.toMutableList()
                                val tmp = ids[idx + 1]; ids[idx + 1] = ids[idx]; ids[idx] = tmp
                                scope.launch { repository.reorderPages(documentId, ids) }
                            },
                            onDelete = { pendingDeletePage = page }
                        )
                    }
                }
            }
        }
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Document") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("Title") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (renameInput.isNotBlank()) {
                        scope.launch { repository.renameDocument(documentId, renameInput) }
                    }
                    showRenameDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            }
        )
    }

    pendingDeletePage?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeletePage = null },
            title = { Text("Delete Page ${target.pageIndex + 1}?") },
            text = { Text("This removes the page from the document. Remaining pages will renumber automatically.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        repository.deletePage(documentId, target.id)
                        snackbarHost.showSnackbar("Removed page ${target.pageIndex + 1}.")
                    }
                    pendingDeletePage = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePage = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun PageThumbnailCard(
    page: Page,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    dispatchers: DispatcherProvider,
    onClick: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onDelete: () -> Unit
) {
    val thumbPath = page.thumbnailPath ?: page.processedPath ?: page.originalPath
    val fileStamp = remember(
        thumbPath,
        page.processingStatus,
        page.cornersNormalized,
        page.enhancementProfile,
        page.rotationDegrees,
        page.width,
        page.height
    ) {
        runCatching { File(thumbPath).lastModified() }.getOrDefault(0L)
    }

    val thumbBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        thumbPath,
        fileStamp,
        page.processingStatus,
        page.cornersNormalized,
        page.enhancementProfile,
        page.rotationDegrees
    ) {
        value = withContext(dispatchers.io) {
            ExifBitmapDecoder.decodeUprightBounded(
                file = File(thumbPath),
                maxLongSide = 480
            )?.asImageBitmap()
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (thumbBitmap != null) {
                    Image(
                        bitmap = thumbBitmap!!,
                        contentDescription = "Page ${page.pageIndex + 1}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text("Loading...", style = MaterialTheme.typography.bodySmall)
                }
                if (page.qualityFlags.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Quality warning",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(20.dp)
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "P${page.pageIndex + 1}",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 6.dp)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onMoveLeft, enabled = canMoveLeft, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = "Move page earlier", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onMoveRight, enabled = canMoveRight, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ChevronRight, contentDescription = "Move page later", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete page ${page.pageIndex + 1}", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}
