package com.pagesnap.scanner.feature.export

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.export.CompressionPreset
import com.pagesnap.scanner.core.export.DocumentExportManager
import com.pagesnap.scanner.core.export.ExportOptions
import com.pagesnap.scanner.core.export.ExportOutcome
import com.pagesnap.scanner.core.export.PaperSize
import com.pagesnap.scanner.core.ocr.OcrPipeline
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportScreen(
    documentId: String,
    repository: DocumentRepository,
    exportManager: DocumentExportManager,
    ocrPipeline: OcrPipeline,
    dispatchers: DispatcherProvider,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHost = remember { SnackbarHostState() }

    val document by repository.observeDocument(documentId).collectAsState(initial = null)
    val pages by repository.observePages(documentId).collectAsState(initial = emptyList())

    var selectedFormat by remember { mutableStateOf(ExportFormat.PDF_SEARCHABLE) }
    var selectedPaper by remember { mutableStateOf(PaperSize.A4) }
    var selectedCompression by remember { mutableStateOf(CompressionPreset.BALANCED) }
    var jpegQuality by remember { mutableFloatStateOf(CompressionPreset.BALANCED.jpegQuality.toFloat()) }

    // Optional Exact Target Size (KB) for exam & govt upload portals
    var selectedTargetKb by remember { mutableStateOf<Int?>(null) }

    // Optional 1-Tap Privacy Watermark (off by default for zero clutter)
    val todayShort = remember { SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date()).uppercase(Locale.getDefault()) }
    var watermarkEnabled by remember { mutableStateOf(false) }
    var watermarkText by remember { mutableStateOf("FOR KYC ONLY · $todayShort") }
    var passwordEnabled by remember { mutableStateOf(false) }
    var pdfPasswordInput by remember { mutableStateOf("") }

    var showAdvanced by remember { mutableStateOf(false) }
    var pageRangeText by remember { mutableStateOf("") }
    var includePageNumbers by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }
    var exportStatusLabel by remember { mutableStateOf("Building & Validating...") }
    var lastOutcome by remember { mutableStateOf<ExportOutcome?>(null) }

    val safSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { targetUri: Uri? ->
        val outcome = lastOutcome ?: return@rememberLauncherForActivityResult
        if (targetUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(dispatchers.io) {
                    val src = File(outcome.record.filePath)
                    context.contentResolver.openOutputStream(targetUri)?.use { out ->
                        FileInputStream(src).use { input -> input.copyTo(out) }
                        out.flush()
                    }
                }
                snackbarHost.showSnackbar("Saved ${outcome.fileName} to selected folder.")
            } catch (e: Exception) {
                snackbarHost.showSnackbar("Could not write to chosen destination.")
            }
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
                    Column {
                        Text(
                            text = "Export & Compress",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${document?.title ?: "Document"} · ${pages.size} page(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card 1: Format & Paper Size
            StudioSectionCard(title = "Output Format") {
                val formats = listOf(
                    ExportFormat.PDF_SEARCHABLE to "Searchable PDF",
                    ExportFormat.PDF_IMAGE to "Image PDF",
                    ExportFormat.DOCX_EDITABLE to "Editable DOCX",
                    ExportFormat.DOCX_ORIGINAL_LAYOUT to "Layout DOCX",
                    ExportFormat.MARKDOWN to "Markdown",
                    ExportFormat.TXT to "Plain Text",
                    ExportFormat.IMAGES_JPG to "JPG Zip"
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(formats) { (fmt, label) ->
                        FilterChip(
                            selected = selectedFormat == fmt,
                            onClick = { selectedFormat = fmt },
                            label = { Text(label) }
                        )
                    }
                }

                if (selectedFormat == ExportFormat.PDF_SEARCHABLE ||
                    selectedFormat == ExportFormat.PDF_IMAGE ||
                    selectedFormat == ExportFormat.DOCX_ORIGINAL_LAYOUT ||
                    selectedFormat == ExportFormat.DOCX_EDITABLE
                ) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Paper Size",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PaperSize.entries) { sz ->
                            FilterChip(
                                selected = selectedPaper == sz,
                                onClick = { selectedPaper = sz },
                                label = { Text(sz.label) }
                            )
                        }
                    }
                }
            }

            // Card 2: Compression & Exact Target Size
            if (selectedFormat == ExportFormat.PDF_SEARCHABLE ||
                selectedFormat == ExportFormat.PDF_IMAGE ||
                selectedFormat == ExportFormat.DOCX_ORIGINAL_LAYOUT ||
                selectedFormat == ExportFormat.IMAGES_JPG
            ) {
                StudioSectionCard(title = "File Size & Compression") {
                    Text(
                        "Fit Under Limit (Optional)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val targetOptions: List<Pair<Int?, String>> = listOf(
                        null to "Auto",
                        100 to "≤ 100 KB",
                        200 to "≤ 200 KB",
                        300 to "≤ 300 KB",
                        500 to "≤ 500 KB",
                        1024 to "≤ 1 MB"
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(targetOptions) { (kb, label) ->
                            FilterChip(
                                selected = selectedTargetKb == kb,
                                onClick = { selectedTargetKb = kb },
                                label = { Text(label) }
                            )
                        }
                    }

                    if (selectedTargetKb == null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Quality Preset",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(CompressionPreset.entries) { preset ->
                                FilterChip(
                                    selected = selectedCompression == preset,
                                    onClick = {
                                        selectedCompression = preset
                                        jpegQuality = preset.jpegQuality.toFloat()
                                    },
                                    label = { Text(preset.label) }
                                )
                            }
                        }
                        Text(
                            text = "${selectedCompression.description} (max ${selectedCompression.maxLongSidePx} px · ${jpegQuality.roundToInt()}% quality)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = jpegQuality,
                            onValueChange = { jpegQuality = it },
                            valueRange = 35f..95f
                        )
                    } else {
                        Text(
                            text = "Automatically picks the sharpest quality that fits under ${if (selectedTargetKb == 1024) "1 MB" else "$selectedTargetKb KB"}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Card 3: Privacy Watermark
                StudioSectionCard(title = "Privacy Protection") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Privacy Watermark", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "Stamp purpose & date when sharing IDs or KYC copies",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = watermarkEnabled, onCheckedChange = { watermarkEnabled = it })
                    }

                    if (watermarkEnabled) {
                        val wmPresets = listOf(
                            "FOR KYC ONLY · $todayShort" to "KYC Only",
                            "FOR BANK USE ONLY · $todayShort" to "Bank Use",
                            "SELF ATTESTED · $todayShort" to "Self Attested",
                            "CONFIDENTIAL · $todayShort" to "Confidential"
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(wmPresets) { (fullText, shortLabel) ->
                                FilterChip(
                                    selected = watermarkText == fullText,
                                    onClick = { watermarkText = fullText },
                                    label = { Text(shortLabel) }
                                )
                            }
                        }
                        OutlinedTextField(
                            value = watermarkText,
                            onValueChange = { watermarkText = it },
                            label = { Text("Watermark text") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (selectedFormat == ExportFormat.PDF_SEARCHABLE || selectedFormat == ExportFormat.PDF_IMAGE) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Password Protect PDF", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "128-bit offline PDF encryption before sharing",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = passwordEnabled, onCheckedChange = { passwordEnabled = it })
                        }
                        if (passwordEnabled) {
                            OutlinedTextField(
                                value = pdfPasswordInput,
                                onValueChange = { pdfPasswordInput = it },
                                label = { Text("PDF open password") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // Collapsible Advanced Options
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    TextButton(
                        onClick = { showAdvanced = !showAdvanced },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Advanced Settings", style = MaterialTheme.typography.labelLarge)
                            Icon(
                                imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null
                            )
                        }
                    }

                    if (showAdvanced) {
                        Column(
                            modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = pageRangeText,
                                onValueChange = { pageRangeText = it },
                                label = { Text("Page range (blank = all, e.g. 1-5, 8)") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (selectedFormat == ExportFormat.PDF_IMAGE || selectedFormat == ExportFormat.PDF_SEARCHABLE) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = includePageNumbers,
                                        onCheckedChange = { includePageNumbers = it }
                                    )
                                    Text("Include page numbers at bottom", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }

            if (isExporting) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(999.dp))
                )
            }

            Button(
                onClick = {
                    if (isExporting || pages.isEmpty()) return@Button
                    scope.launch {
                        isExporting = true
                        try {
                            val needsOcr = selectedFormat == ExportFormat.PDF_SEARCHABLE ||
                                selectedFormat == ExportFormat.DOCX_EDITABLE ||
                                selectedFormat == ExportFormat.TXT ||
                                selectedFormat == ExportFormat.MARKDOWN
                            if (needsOcr) {
                                val existingOcrPageIds = repository.getOcrBlocksForDocument(documentId)
                                    .map { it.pageId }
                                    .toSet()
                                val missingOcrPages = pages.filter { it.id !in existingOcrPageIds }
                                if (missingOcrPages.isNotEmpty()) {
                                    exportStatusLabel = "Running on-device OCR (${missingOcrPages.size} page(s))..."
                                    for (pg in missingOcrPages) {
                                        runCatching { ocrPipeline.recognizePage(pg.id) }
                                    }
                                }
                            }

                            exportStatusLabel = if (selectedTargetKb != null) {
                                "Optimizing to fit under ${if (selectedTargetKb == 1024) "1 MB" else "$selectedTargetKb KB"}..."
                            } else {
                                "Compressing & Validating..."
                            }
                            val outcome = exportManager.exportDocument(
                                documentId = documentId,
                                options = ExportOptions(
                                    format = selectedFormat,
                                    paperSize = selectedPaper,
                                    jpegQuality = jpegQuality.roundToInt(),
                                    maxLongSidePx = selectedCompression.maxLongSidePx,
                                    compressionPreset = selectedCompression,
                                    targetMaxBytes = selectedTargetKb?.let { it.toLong() * 1024L },
                                    watermarkText = if (watermarkEnabled) watermarkText.trim().takeIf { it.isNotEmpty() } else null,
                                    pdfPassword = if (passwordEnabled && (selectedFormat == ExportFormat.PDF_SEARCHABLE || selectedFormat == ExportFormat.PDF_IMAGE)) {
                                        pdfPasswordInput.trim().takeIf { it.isNotEmpty() }
                                    } else null,
                                    includePageNumbers = includePageNumbers,
                                    pageRangeText = pageRangeText
                                )
                            )
                            lastOutcome = outcome
                            snackbarHost.showSnackbar("Validated ${outcome.fileName} (${formatBytes(outcome.byteSize)}).")
                        } catch (e: Exception) {
                            snackbarHost.showSnackbar(e.message ?: "Export failed — you can retry without rescanning.")
                        } finally {
                            isExporting = false
                        }
                    }
                },
                enabled = pages.isNotEmpty() && !isExporting,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
            ) {
                Icon(Icons.Default.FileDownload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (isExporting) exportStatusLabel else "Generate & Validate Export")
            }

            lastOutcome?.let { outcome ->
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Export Verified", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        val ocrPct = if (outcome.pageCountIncluded > 0) {
                            (outcome.ocrCoveredPages * 100) / outcome.pageCountIncluded
                        } else 0
                        Text(
                            text = "${outcome.fileName}\n" +
                                "${outcome.pageCountIncluded} page(s) · ${formatBytes(outcome.byteSize)} · OCR coverage: $ocrPct% (${outcome.ocrCoveredPages}/${outcome.pageCountIncluded})" +
                                if (outcome.hasSearchableTextLayer) "\nSearchable PDF text layer verified" else "",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    val file = File(outcome.record.filePath)
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file
                                    )
                                    val mime = mimeTypeFor(outcome.record.format)
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = mime
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Share ${outcome.fileName}"))
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Share")
                            }

                            OutlinedButton(
                                onClick = { safSaveLauncher.launch(outcome.fileName) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.SaveAlt, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Save As")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

private fun mimeTypeFor(format: ExportFormat): String = when (format) {
    ExportFormat.PDF_IMAGE, ExportFormat.PDF_SEARCHABLE -> "application/pdf"
    ExportFormat.DOCX_ORIGINAL_LAYOUT, ExportFormat.DOCX_EDITABLE -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    ExportFormat.TXT -> "text/plain"
    ExportFormat.MARKDOWN -> "text/markdown"
    ExportFormat.IMAGES_JPG -> "application/zip"
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
