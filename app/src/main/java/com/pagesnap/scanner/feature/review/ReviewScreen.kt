package com.pagesnap.scanner.feature.review

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.model.ScanMode
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.export.CompressionPreset
import com.pagesnap.scanner.core.export.DocumentExportManager
import com.pagesnap.scanner.core.export.ExportOptions
import com.pagesnap.scanner.core.export.PaperSize
import com.pagesnap.scanner.core.ocr.OcrPipeline
import com.pagesnap.scanner.core.storage.BookMetadataStore
import com.pagesnap.scanner.core.storage.DocumentImportHelper
import com.pagesnap.scanner.core.vision.BookIntegrityAnalyzer
import com.pagesnap.scanner.core.vision.BookIntegrityReport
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
    exportManager: DocumentExportManager,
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
    var isQuickSharing by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameInput by remember { mutableStateOf("") }
    var pendingDeletePage by remember { mutableStateOf<Page?>(null) }
    var integrityReport by remember { mutableStateOf<BookIntegrityReport?>(null) }
    var showBookSearch by remember { mutableStateOf(false) }
    var bookSearchQuery by remember { mutableStateOf("") }
    var matchingPageIds by remember { mutableStateOf<Set<String>?>(null) }

    LaunchedEffect(bookSearchQuery, pages.size) {
        val q = bookSearchQuery.trim()
        if (q.isEmpty()) {
            matchingPageIds = null
        } else {
            val ocrBlocks = repository.getOcrBlocksForDocument(documentId)
            val ocrMatched = ocrBlocks
                .filter { it.text.contains(q, ignoreCase = true) }
                .map { it.pageId }
                .toSet()
            val noteMatched = pages
                .filter { BookMetadataStore.getNote(context, it.id).contains(q, ignoreCase = true) }
                .map { it.id }
                .toSet()
            matchingPageIds = ocrMatched + noteMatched
        }
    }
    val visiblePages = remember(pages, matchingPageIds) {
        val ids = matchingPageIds
        if (ids == null) pages else pages.filter { it.id in ids }
    }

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
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            try {
                val added = DocumentImportHelper.importUrisIntoDocument(
                    context = context,
                    repository = repository,
                    documentId = documentId,
                    uris = uris
                )
                if (added > 0) {
                    snackbarHost.showSnackbar("Added $added page(s).")
                } else {
                    snackbarHost.showSnackbar("No readable PDF pages or images were found.")
                }
            } catch (e: Exception) {
                snackbarHost.showSnackbar(e.message ?: "Import failed.")
            } finally {
                isImporting = false
            }
        }
    }

    val busy = isProcessingBatch || isRunningOcr || isQuickSharing || isImporting

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    Column {
                        Text(
                            text = document?.title ?: "Review Document",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${pages.size} ${if (pages.size == 1) "page" else "pages"} · Tap any page to edit",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    // Search within this book (OCR text + page notes)
                    IconButton(
                        enabled = pages.isNotEmpty(),
                        onClick = {
                            showBookSearch = !showBookSearch
                            if (!showBookSearch) bookSearchQuery = ""
                        }
                    ) {
                        Icon(Icons.Default.Search, contentDescription = "Search inside this book")
                    }
                    // 1-Tap Book Integrity, Missing Pages, Duplicates & Chapters Check
                    IconButton(
                        enabled = pages.isNotEmpty() && !busy,
                        onClick = {
                            scope.launch {
                                val ocrByPage = repository.getOcrBlocksForDocument(documentId).groupBy { it.pageId }
                                integrityReport = BookIntegrityAnalyzer.analyze(pages, ocrByPage)
                            }
                        }
                    ) {
                        Icon(Icons.Default.FactCheck, contentDescription = "Book check and chapters")
                    }
                    // 1-Tap Quick Share PDF right from the Review screen
                    IconButton(
                        enabled = pages.isNotEmpty() && !busy,
                        onClick = {
                            scope.launch {
                                isQuickSharing = true
                                try {
                                    val hasOcr = repository.getOcrBlocksForDocument(documentId).isNotEmpty()
                                    val outcome = exportManager.exportDocument(
                                        documentId = documentId,
                                        options = ExportOptions(
                                            format = if (hasOcr) ExportFormat.PDF_SEARCHABLE else ExportFormat.PDF_IMAGE,
                                            paperSize = PaperSize.A4,
                                            jpegQuality = CompressionPreset.BALANCED.jpegQuality,
                                            maxLongSidePx = CompressionPreset.BALANCED.maxLongSidePx,
                                            compressionPreset = CompressionPreset.BALANCED
                                        )
                                    )
                                    val file = File(outcome.record.filePath)
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file
                                    )
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/pdf"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Share ${outcome.fileName}"))
                                } catch (e: Exception) {
                                    snackbarHost.showSnackbar(e.message ?: "Quick share failed.")
                                } finally {
                                    isQuickSharing = false
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Quick Share PDF")
                    }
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
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (busy || pages.isEmpty()) return@FilledTonalButton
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
                        enabled = pages.isNotEmpty() && !busy,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                    ) {
                        Icon(Icons.Default.DocumentScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isRunningOcr) "Reading..." else "Run OCR")
                    }

                    Button(
                        onClick = { onOpenExport(documentId) },
                        enabled = pages.isNotEmpty() && !busy,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1.15f)
                            .height(50.dp)
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export (${pages.size})")
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHost) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (busy) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(999.dp))
                )
            }

            if (showBookSearch) {
                OutlinedTextField(
                    value = bookSearchQuery,
                    onValueChange = { bookSearchQuery = it },
                    placeholder = { Text("Search OCR text or notes in this book") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = {
                            bookSearchQuery = ""
                            showBookSearch = false
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Close search")
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onScanMorePages(documentId, ScanMode.SINGLE_PAGE) },
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Scan")
                }

                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("application/pdf", "image/*")) },
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add PDF / Img")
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
                        text = "No pages yet. Tap Add Scan or Add PDF / Img to begin.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(visiblePages, key = { _, p -> p.id }) { _, page ->
                        val idx = pages.indexOfFirst { it.id == page.id }.coerceAtLeast(0)
                        val pageBookmarked = remember(page.id, pages.size) {
                            BookMetadataStore.isBookmarked(context, page.id)
                        }
                        PageThumbnailCard(
                            page = page,
                            isBookmarked = pageBookmarked,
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

    integrityReport?.let { report ->
        val bookmarkedPages = pages.filter { BookMetadataStore.isBookmarked(context, it.id) }
        AlertDialog(
            onDismissRequest = { integrityReport = null },
            title = {
                Text("Book Check · ${report.qualityScore}/100", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "${report.totalPages} page(s) · OCR on ${report.ocrCoveredPages}/${report.totalPages} page(s)" +
                            if (report.detectedPrintedNumbers.isNotEmpty()) " · ${report.detectedPrintedNumbers.size} printed page #s read" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (report.issues.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "All pages look clean — no missing gaps, duplicates, or quality issues found.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    } else {
                        Text("Attention Needed (${report.issues.size})", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        for (issue in report.issues) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        integrityReport = null
                                        onOpenPageEditor(issue.targetPageId)
                                    }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(issue.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    Text(issue.detail, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }

                    if (bookmarkedPages.isNotEmpty()) {
                        Text("Bookmarks (${bookmarkedPages.size})", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        for (bm in bookmarkedPages) {
                            val note = BookMetadataStore.getNote(context, bm.id)
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        integrityReport = null
                                        onOpenPageEditor(bm.id)
                                    }
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                    Text("Page ${bm.pageIndex + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    if (note.isNotBlank()) {
                                        Text(note, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }

                    if (report.chapters.isNotEmpty()) {
                        Text("Detected Chapters (${report.chapters.size})", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        for (ch in report.chapters) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        integrityReport = null
                                        onOpenPageEditor(ch.pageId)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        ch.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("P${ch.pageIndex + 1}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { integrityReport = null }) { Text("Close") }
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
    isBookmarked: Boolean,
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

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.76f)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center
            ) {
                if (thumbBitmap != null) {
                    Image(
                        bitmap = thumbBitmap!!,
                        contentDescription = "Page ${page.pageIndex + 1}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp)
                    )
                } else {
                    Text(
                        "Loading...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Floating page number pill badge
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xCC0F172A),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Text(
                        text = "${page.pageIndex + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }

                if (isBookmarked) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = if (page.qualityFlags.isNotEmpty()) 36.dp else 8.dp)
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bookmark,
                            contentDescription = "Bookmarked",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                if (page.qualityFlags.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.errorContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Quality warning",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onMoveLeft, enabled = canMoveLeft, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = "Move page earlier", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onMoveRight, enabled = canMoveRight, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.ChevronRight, contentDescription = "Move page later", modifier = Modifier.size(18.dp))
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete page ${page.pageIndex + 1}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}
