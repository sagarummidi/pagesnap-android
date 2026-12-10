package com.pagesnap.scanner.feature.home

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.data.model.Document
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ScanMode
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.export.CompressionPreset
import com.pagesnap.scanner.core.export.DocumentExportManager
import com.pagesnap.scanner.core.export.ExportOptions
import com.pagesnap.scanner.core.export.PaperSize
import com.pagesnap.scanner.core.storage.BookMetadataStore
import com.pagesnap.scanner.core.storage.DocumentImportHelper
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    repository: DocumentRepository,
    exportManager: DocumentExportManager,
    dispatchers: DispatcherProvider,
    onStartScan: (documentId: String, mode: ScanMode) -> Unit,
    onOpenDocument: (documentId: String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val documents by repository.observeDocuments().collectAsState(initial = emptyList())
    var searchQuery by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<Document?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Document?>(null) }
    var categoryTarget by remember { mutableStateOf<Document?>(null) }
    var selectedCategory by remember { mutableStateOf("All") }
    var categoryTick by remember { mutableStateOf(0) }
    var isImporting by remember { mutableStateOf(false) }
    var importProgressText by remember { mutableStateOf<String?>(null) }

    // Clean, opt-in Merge mode (zero clutter until tapped)
    var mergeMode by remember { mutableStateOf(false) }
    var selectedForMerge by remember { mutableStateOf<List<String>>(emptyList()) }

    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val importPdfOrImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            importProgressText = "Preparing import..."
            var createdDocId: String? = null
            try {
                val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
                val firstName = DocumentImportHelper.resolveDisplayName(context, uris.first())
                val title = DocumentImportHelper.cleanTitleFromFileName(
                    fileName = if (uris.size == 1) firstName else null,
                    fallback = "Imported $stamp"
                )
                val doc = repository.createDraftDocument(title)
                createdDocId = doc.id

                val importedCount = DocumentImportHelper.importUrisIntoDocument(
                    context = context,
                    repository = repository,
                    documentId = doc.id,
                    uris = uris,
                    onProgress = { msg -> importProgressText = msg }
                )
                if (importedCount > 0) {
                    onOpenDocument(doc.id)
                } else {
                    repository.deleteDocument(doc.id)
                    snackbarHost.showSnackbar("No readable PDF pages or images were found.")
                }
            } catch (e: Exception) {
                createdDocId?.let { id ->
                    runCatching {
                        if (repository.getPages(id).isEmpty()) repository.deleteDocument(id)
                    }
                }
                snackbarHost.showSnackbar(e.message ?: "Could not import file.")
            } finally {
                isImporting = false
                importProgressText = null
            }
        }
    }

    var ocrMatchedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(searchQuery) {
        val q = searchQuery.trim()
        ocrMatchedIds = if (q.length >= 2) {
            repository.searchDocumentIdsByOcrText(q).toSet()
        } else {
            emptySet()
        }
    }

    val filteredDocs = remember(documents, searchQuery, ocrMatchedIds, selectedCategory, categoryTick) {
        val catFiltered = if (selectedCategory == "All") {
            documents
        } else {
            documents.filter { BookMetadataStore.getCategory(context, it.id) == selectedCategory }
        }
        if (searchQuery.isBlank()) catFiltered
        else catFiltered.filter {
            it.title.contains(searchQuery.trim(), ignoreCase = true) || it.id in ocrMatchedIds
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    if (mergeMode) {
                        Text(
                            text = "Merge (${selectedForMerge.size} selected)",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            PageSnapBrandMark()
                            Text(
                                text = "PageSnap",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                            ) {
                                Text(
                                    text = "Offline",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    if (mergeMode) {
                        IconButton(onClick = {
                            mergeMode = false
                            selectedForMerge = emptyList()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel merge")
                        }
                    }
                },
                actions = {
                    if (!mergeMode && documents.size >= 2) {
                        IconButton(onClick = {
                            mergeMode = true
                            selectedForMerge = emptyList()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.MergeType, contentDescription = "Merge documents")
                        }
                    }
                    if (!mergeMode) {
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = "Open settings")
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (mergeMode) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                if (selectedForMerge.size < 2 || isImporting) return@Button
                                scope.launch {
                                    isImporting = true
                                    importProgressText = "Merging documents..."
                                    try {
                                        val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
                                        val merged = repository.mergeDocuments(
                                            documentIds = selectedForMerge,
                                            mergedTitle = "Merged $stamp"
                                        )
                                        mergeMode = false
                                        selectedForMerge = emptyList()
                                        onOpenDocument(merged.id)
                                    } catch (e: Exception) {
                                        snackbarHost.showSnackbar(e.message ?: "Could not merge documents.")
                                    } finally {
                                        isImporting = false
                                        importProgressText = null
                                    }
                                }
                            },
                            enabled = selectedForMerge.size >= 2 && !isImporting,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.MergeType, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Merge ${selectedForMerge.size} Documents into One")
                        }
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
            if (!mergeMode) {
                HeroScanCard(
                    enabled = !isImporting,
                    onClick = {
                        scope.launch {
                            val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
                            val doc = repository.createDraftDocument("Scan $stamp")
                            onStartScan(doc.id, ScanMode.SINGLE_PAGE)
                        }
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StudioQuickTile(
                        icon = Icons.Default.Book,
                        label = "Book",
                        subtitle = "2-page split",
                        enabled = !isImporting,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch {
                                val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
                                val doc = repository.createDraftDocument("Book $stamp")
                                BookMetadataStore.setCategory(context, doc.id, "Books")
                                onStartScan(doc.id, ScanMode.DOUBLE_PAGE_BOOK)
                            }
                        }
                    )

                    StudioQuickTile(
                        icon = Icons.Default.Badge,
                        label = "ID Card",
                        subtitle = "Front + Back",
                        enabled = !isImporting,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch {
                                val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
                                val doc = repository.createDraftDocument("ID Card $stamp")
                                BookMetadataStore.setCategory(context, doc.id, "IDs")
                                onStartScan(doc.id, ScanMode.ID_CARD)
                            }
                        }
                    )

                    StudioQuickTile(
                        icon = Icons.Default.UploadFile,
                        label = "Import",
                        subtitle = "PDF & Photos",
                        enabled = !isImporting,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            importPdfOrImagesLauncher.launch(arrayOf("application/pdf", "image/*"))
                        }
                    )
                }
            }

            if (isImporting) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = importProgressText ?: "Working...",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }
                }
            }

            if (documents.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search documents or OCR text") },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (!mergeMode && documents.isNotEmpty()) {
                val categories = listOf("All") + BookMetadataStore.DEFAULT_CATEGORIES
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(categories) { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(cat) }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (mergeMode) {
                        "Tap 2+ documents in merge order"
                    } else {
                        "Your Library"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!mergeMode && documents.isNotEmpty()) {
                    Text(
                        text = "${filteredDocs.size} ${if (filteredDocs.size == 1) "file" else "files"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (filteredDocs.isEmpty()) {
                EmptyLibraryState(
                    isSearching = documents.isNotEmpty(),
                    searchQuery = searchQuery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredDocs, key = { it.id }) { doc ->
                        val isSelected = doc.id in selectedForMerge
                        DocumentRowCard(
                            document = doc,
                            repository = repository,
                            dispatchers = dispatchers,
                            mergeMode = mergeMode,
                            selectedForMerge = isSelected,
                            onClick = {
                                if (mergeMode) {
                                    selectedForMerge = if (isSelected) {
                                        selectedForMerge - doc.id
                                    } else {
                                        selectedForMerge + doc.id
                                    }
                                } else {
                                    onOpenDocument(doc.id)
                                }
                            },
                            onQuickShare = {
                                if (isImporting) return@DocumentRowCard
                                scope.launch {
                                    isImporting = true
                                    importProgressText = "Preparing PDF for ${doc.title}..."
                                    try {
                                        val hasOcr = repository.getOcrBlocksForDocument(doc.id).isNotEmpty()
                                        val outcome = exportManager.exportDocument(
                                            documentId = doc.id,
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
                                        isImporting = false
                                        importProgressText = null
                                    }
                                }
                            },
                            categoryLabel = BookMetadataStore.getCategory(context, doc.id),
                            onSetCategory = { categoryTarget = doc },
                            onRename = {
                                renameTarget = doc
                                renameText = doc.title
                            },
                            onDelete = { deleteTarget = doc }
                        )
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Document") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("Title") }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val updated = renameText.trim()
                        if (updated.isNotEmpty()) {
                            scope.launch { repository.renameDocument(target.id, updated) }
                        }
                        renameTarget = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    categoryTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { categoryTarget = null },
            title = { Text("Move \"${target.title}\"") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BookMetadataStore.DEFAULT_CATEGORIES.forEach { cat ->
                        val active = BookMetadataStore.getCategory(context, target.id) == cat
                        FilterChip(
                            selected = active,
                            onClick = {
                                BookMetadataStore.setCategory(context, target.id, cat)
                                categoryTick++
                                categoryTarget = null
                            },
                            label = { Text(cat) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { categoryTarget = null }) { Text("Close") }
            }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete \"${target.title}\"?") },
            text = { Text("This permanently deletes all ${target.pageCount} page(s) and OCR text in this document.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            repository.deleteDocument(target.id)
                            snackbarHost.showSnackbar("Deleted \"${target.title}\".")
                        }
                        deleteTarget = null
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
    }
}

/**
 * Matching in-app miniature brand mark echoing the redesigned launcher icon:
 * sculpted sapphire-emerald card + crisp white page + glowing cyan scan beam.
 */
@Composable
private fun PageSnapBrandMark() {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF0F766E), Color(0xFF0A3A3D), Color(0xFF071622))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            val w = size.width
            val h = size.height
            // Back emerald sheet
            drawRoundRect(
                color = Color(0xFF34D399),
                topLeft = Offset(w * 0.14f, h * 0.14f),
                size = Size(w * 0.56f, h * 0.72f),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            )
            // Front crisp white sheet
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(w * 0.26f, h * 0.10f),
                size = Size(w * 0.58f, h * 0.76f),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            )
            // Luminous scan beam
            drawRoundRect(
                color = Color(0xFF2DD4BF),
                topLeft = Offset(w * 0.06f, h * 0.58f),
                size = Size(w * 0.88f, h * 0.13f),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            )
        }
    }
}

@Composable
private fun HeroScanCard(
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color.Transparent,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF0A3A3D), Color(0xFF0D7A5F), Color(0xFF14B8A6))
                )
            )
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Scan Document",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = "Point & hold 1s for auto-capture",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.88f)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun StudioQuickTile(
    icon: ImageVector,
    label: String,
    subtitle: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptyLibraryState(
    isSearching: Boolean,
    searchQuery: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSearching) Icons.Default.Search else Icons.Default.DocumentScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Text(
                    text = if (isSearching) "No matching documents" else "Ready to scan",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (isSearching) {
                        "No titles or recognized text match \"$searchQuery\"."
                    } else {
                        "Tap Scan Document above, capture a 2-page Book, scan an ID Card, or import any PDF."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun DocumentRowCard(
    document: Document,
    repository: DocumentRepository,
    dispatchers: DispatcherProvider,
    mergeMode: Boolean,
    selectedForMerge: Boolean,
    onClick: () -> Unit,
    categoryLabel: String,
    onSetCategory: () -> Unit,
    onQuickShare: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val dateLabel = remember(document.updatedAtEpochMs) {
        SimpleDateFormat("MMM d · HH:mm", Locale.getDefault()).format(Date(document.updatedAtEpochMs))
    }
    var menuExpanded by remember { mutableStateOf(false) }

    val coverBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        document.id,
        document.pageCount,
        document.updatedAtEpochMs
    ) {
        value = withContext(dispatchers.io) {
            val firstPage = runCatching { repository.getPages(document.id).firstOrNull() }.getOrNull()
            val path = firstPage?.thumbnailPath ?: firstPage?.processedPath ?: firstPage?.originalPath
            if (path.isNullOrBlank()) {
                null
            } else {
                ExifBitmapDecoder.decodeUprightBounded(File(path), maxLongSide = 220)?.asImageBitmap()
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selectedForMerge) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (selectedForMerge) 1.5.dp else 1.dp,
            color = if (selectedForMerge) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (mergeMode) {
                Checkbox(checked = selectedForMerge, onCheckedChange = { onClick() })
                Spacer(Modifier.width(4.dp))
            }

            // Live miniature Page-1 cover thumbnail
            Box(
                modifier = Modifier
                    .size(width = 48.dp, height = 64.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(
                        width = 0.75.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = RoundedCornerShape(10.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (coverBitmap != null) {
                    Image(
                        bitmap = coverBitmap!!,
                        contentDescription = "${document.title} cover",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = document.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = "${document.pageCount} ${if (document.pageCount == 1) "page" else "pages"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = "$categoryLabel · $dateLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!mergeMode) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "Document options",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        if (document.pageCount > 0) {
                            DropdownMenuItem(
                                text = { Text("Quick Share PDF") },
                                leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onQuickShare()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Category ($categoryLabel)") },
                            leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onSetCategory()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}
