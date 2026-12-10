package com.pagesnap.scanner.feature.home

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pagesnap.scanner.core.data.model.Document
import com.pagesnap.scanner.core.data.model.ScanMode
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.storage.DocumentImportHelper
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    repository: DocumentRepository,
    onStartScan: (documentId: String, mode: ScanMode) -> Unit,
    onOpenDocument: (documentId: String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val documents by repository.observeDocuments().collectAsState(initial = emptyList())
    var searchQuery by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<Document?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Document?>(null) }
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

    val filteredDocs = remember(documents, searchQuery, ocrMatchedIds) {
        if (searchQuery.isBlank()) documents
        else documents.filter {
            it.title.contains(searchQuery.trim(), ignoreCase = true) || it.id in ocrMatchedIds
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (mergeMode) "Select Docs to Merge (${selectedForMerge.size})" else "PageSnap",
                        fontWeight = FontWeight.Bold
                    )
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
                            Icon(Icons.Default.MergeType, contentDescription = "Merge documents")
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
                Surface(tonalElevation = 3.dp) {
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
                                    }
                                }
                            },
                            enabled = selectedForMerge.size >= 2 && !isImporting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                        ) {
                            Icon(Icons.Default.MergeType, contentDescription = null)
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
                // Clean 3-button quick capture bar: Scan | Book | ID Card
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
                                val doc = repository.createDraftDocument("Scan $stamp")
                                onStartScan(doc.id, ScanMode.SINGLE_PAGE)
                            }
                        },
                        enabled = !isImporting,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(1.1f)
                            .height(52.dp)
                    ) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Scan", maxLines = 1)
                    }

                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
                                val doc = repository.createDraftDocument("Book $stamp")
                                onStartScan(doc.id, ScanMode.DOUBLE_PAGE_BOOK)
                            }
                        },
                        enabled = !isImporting,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Icon(Icons.Default.Book, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Book", maxLines = 1)
                    }

                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
                                val doc = repository.createDraftDocument("ID Card $stamp")
                                onStartScan(doc.id, ScanMode.ID_CARD)
                            }
                        },
                        enabled = !isImporting,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(1.05f)
                            .height(52.dp)
                    ) {
                        Icon(Icons.Default.Badge, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("ID Card", maxLines = 1)
                    }
                }

                OutlinedButton(
                    onClick = {
                        importPdfOrImagesLauncher.launch(arrayOf("application/pdf", "image/*"))
                    },
                    enabled = !isImporting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(importProgressText ?: "Import PDF or Images (Convert / Compress)")
                }
            }

            if (isImporting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search titles or OCR text") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = if (mergeMode) {
                    "Tap 2 or more documents in the order you want to combine them"
                } else {
                    "Recent Documents (${filteredDocs.size})"
                },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (filteredDocs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (documents.isEmpty()) {
                            "No scans yet. Tap Scan, Book, ID Card, or Import PDF / Images to begin."
                        } else {
                            "No documents match \"$searchQuery\"."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredDocs, key = { it.id }) { doc ->
                        val isSelected = doc.id in selectedForMerge
                        DocumentRowCard(
                            document = doc,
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

@Composable
private fun DocumentRowCard(
    document: Document,
    mergeMode: Boolean,
    selectedForMerge: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val dateLabel = remember(document.updatedAtEpochMs) {
        SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(document.updatedAtEpochMs))
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selectedForMerge) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (mergeMode) {
                Checkbox(checked = selectedForMerge, onCheckedChange = { onClick() })
                Spacer(Modifier.width(6.dp))
            } else {
                Icon(
                    imageVector = Icons.Default.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = document.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${document.pageCount} page(s) · ${document.status.name} · $dateLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!mergeMode) {
                IconButton(onClick = onRename) {
                    Icon(Icons.Default.Edit, contentDescription = "Rename document")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete document")
                }
            }
        }
    }
}
