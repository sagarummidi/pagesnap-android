package com.pagesnap.scanner.feature.editor

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.QualityFlag
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.ocr.BlockStructureClassifier
import com.pagesnap.scanner.core.ocr.OcrPipeline
import com.pagesnap.scanner.core.vision.PageProcessingPipeline
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageEditorScreen(
    pageId: String,
    repository: DocumentRepository,
    pipeline: PageProcessingPipeline,
    ocrPipeline: OcrPipeline,
    dispatchers: DispatcherProvider,
    onBack: () -> Unit
) {
    val page by repository.observePage(pageId).collectAsState(initial = null)
    val ocrBlocks by repository.observeOcrBlocks(pageId).collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val snackbarHost = remember { SnackbarHostState() }

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Image, 1 = OCR Text
    var showOriginal by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var rotationOffset by remember { mutableIntStateOf(0) }

    val displayPath = if (showOriginal || page?.processedPath == null) {
        page?.originalPath
    } else {
        page?.processedPath
    }

    val previewBitmap by produceState<ImageBitmap?>(initialValue = null, displayPath, page?.processingStatus) {
        value = withContext(dispatchers.io) {
            val path = displayPath ?: return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val maxDim = max(bounds.outWidth, bounds.outHeight)
            if (maxDim <= 0) return@withContext null
            var sample = 1
            while (maxDim / (sample * 2) >= 1280) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val idx = (page?.pageIndex ?: 0) + 1
                    Text(if (showOriginal) "Page $idx (Original)" else "Page $idx")
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (activeTab == 0) {
                        IconButton(onClick = { showOriginal = !showOriginal }) {
                            Icon(Icons.Default.Compare, contentDescription = "Compare original and processed")
                        }
                    } else {
                        IconButton(onClick = {
                            if (ocrBlocks.isNotEmpty()) {
                                clipboard.setText(AnnotatedString(ocrBlocks.joinToString("\n\n") { it.text }))
                                scope.launch { snackbarHost.showSnackbar("Copied recognized text.") }
                            }
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy page text")
                        }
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
        ) {
            TabRow(selectedTabIndex = activeTab) {
                Tab(selected = activeTab == 0, onClick = { activeTab = 0 }, text = { Text("Image") })
                Tab(selected = activeTab == 1, onClick = { activeTab = 1 }, text = { Text("OCR Text (${ocrBlocks.size})") })
            }

            if (activeTab == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val flags = page?.qualityFlags.orEmpty()
                    if (flags.isNotEmpty()) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                                Text(
                                    text = formatQualityWarnings(flags),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        if (previewBitmap != null) {
                            Image(
                                bitmap = previewBitmap!!,
                                contentDescription = "Page preview",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (isBusy) CircularProgressIndicator()
                    }

                    val activeProfile = page?.enhancementProfile ?: EnhancementProfile.ORIGINAL_COLOR
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(EnhancementProfile.entries) { profile ->
                            FilterChip(
                                selected = activeProfile == profile && !showOriginal,
                                onClick = {
                                    if (isBusy) return@FilterChip
                                    showOriginal = false
                                    scope.launch {
                                        isBusy = true
                                        try {
                                            pipeline.processPage(pageId, profile = profile, extraRotationDegrees = rotationOffset)
                                        } catch (e: Exception) {
                                            snackbarHost.showSnackbar(e.message ?: "Enhancement failed.")
                                        } finally {
                                            isBusy = false
                                        }
                                    }
                                },
                                label = { Text(profileLabel(profile)) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (isBusy) return@OutlinedButton
                                rotationOffset = (rotationOffset + 90) % 360
                                scope.launch {
                                    isBusy = true
                                    try {
                                        pipeline.processPage(pageId, profile = activeProfile, extraRotationDegrees = rotationOffset)
                                    } finally {
                                        isBusy = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Rotate 90°")
                        }

                        OutlinedButton(
                            onClick = {
                                if (isBusy) return@OutlinedButton
                                rotationOffset = 0
                                scope.launch {
                                    isBusy = true
                                    try {
                                        pipeline.resetToOriginal(pageId)
                                        showOriginal = false
                                        snackbarHost.showSnackbar("Reset to untouched original.")
                                    } finally {
                                        isBusy = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Icon(Icons.Default.RestartAlt, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Reset Original")
                        }
                    }
                }
            } else {
                // OCR Text Review Tab
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            if (isBusy) return@OutlinedButton
                            scope.launch {
                                isBusy = true
                                try {
                                    val res = ocrPipeline.recognizePage(pageId)
                                    snackbarHost.showSnackbar("Recognized ${res.blocks.size} text block(s).")
                                } catch (e: Exception) {
                                    snackbarHost.showSnackbar("OCR failed — you can retry safely.")
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.DocumentScanner, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (ocrBlocks.isEmpty()) "Run On-Device OCR" else "Retry OCR")
                    }

                    if (isBusy) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else if (ocrBlocks.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = "No recognized text yet. Tap Run On-Device OCR above.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(ocrBlocks, key = { it.id }) { block ->
                                val lowConf = BlockStructureClassifier.isLowConfidence(block.confidence)
                                Card(
                                    colors = if (lowConf) {
                                        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f))
                                    } else {
                                        CardDefaults.cardColors()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        val label = buildString {
                                            append(block.blockType ?: "TEXT")
                                            if (lowConf) append(" · Low confidence (verify against image)")
                                        }
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = block.text,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun profileLabel(profile: EnhancementProfile): String = when (profile) {
    EnhancementProfile.ORIGINAL_COLOR -> "Original Color"
    EnhancementProfile.GRAYSCALE -> "Grayscale"
    EnhancementProfile.BLACK_AND_WHITE -> "Black & White"
    EnhancementProfile.NOTES -> "Notes"
}

private fun formatQualityWarnings(flags: Set<QualityFlag>): String {
    val parts = mutableListOf<String>()
    if (QualityFlag.BLURRY in flags) parts += "Blurry"
    if (QualityFlag.LOW_LIGHT in flags) parts += "Low light"
    if (QualityFlag.CLIPPED in flags) parts += "Edges clipped"
    if (QualityFlag.EXCESSIVE_SHADOW in flags) parts += "Uneven shadow"
    if (QualityFlag.OCCLUDED in flags) parts += "Partially occluded"
    return "Quality check: ${parts.joinToString(", ")}. Recapture if text is hard to read."
}
