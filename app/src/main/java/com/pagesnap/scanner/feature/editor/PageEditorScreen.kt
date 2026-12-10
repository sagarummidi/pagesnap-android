package com.pagesnap.scanner.feature.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.QualityFlag
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.ocr.BlockStructureClassifier
import com.pagesnap.scanner.core.ocr.OcrPipeline
import com.pagesnap.scanner.core.vision.NormPoint
import com.pagesnap.scanner.core.vision.PageProcessingPipeline
import com.pagesnap.scanner.core.vision.PageQuad
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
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
    var isCropping by remember { mutableStateOf(false) }
    var editableQuad by remember { mutableStateOf<PageQuad?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var rotationOffset by remember { mutableIntStateOf(0) }
    var reloadTick by remember { mutableIntStateOf(0) }

    val useOriginalSource = isCropping || showOriginal || page?.processedPath == null
    val displayPath = if (useOriginalSource) page?.originalPath else page?.processedPath

    val previewBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        displayPath,
        page?.processingStatus,
        useOriginalSource,
        rotationOffset,
        reloadTick
    ) {
        value = withContext(dispatchers.io) {
            val path = displayPath ?: return@withContext null
            decodeExifUprightPreview(
                path = path,
                maxLongSide = 1280,
                extraRotation = if (useOriginalSource) rotationOffset else 0
            )?.asImageBitmap()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val idx = (page?.pageIndex ?: 0) + 1
                    val suffix = when {
                        isCropping -> " (Adjust Crop)"
                        showOriginal -> " (Original)"
                        else -> ""
                    }
                    Text("Page $idx$suffix")
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (isCropping) isCropping = false else onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (activeTab == 0 && !isCropping) {
                        IconButton(onClick = {
                            val currentQuad = PageQuad.deserializeNormalized(page?.cornersNormalized)
                                ?: PageQuad(
                                    topLeft = NormPoint(0.06f, 0.06f),
                                    topRight = NormPoint(0.94f, 0.06f),
                                    bottomRight = NormPoint(0.94f, 0.94f),
                                    bottomLeft = NormPoint(0.06f, 0.94f)
                                )
                            editableQuad = currentQuad
                            isCropping = true
                        }) {
                            Icon(Icons.Default.Crop, contentDescription = "Adjust 4-corner crop")
                        }
                        IconButton(onClick = { showOriginal = !showOriginal }) {
                            Icon(Icons.Default.Compare, contentDescription = "Compare original and processed")
                        }
                    } else if (activeTab == 1) {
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
            if (!isCropping) {
                TabRow(selectedTabIndex = activeTab) {
                    Tab(selected = activeTab == 0, onClick = { activeTab = 0 }, text = { Text("Image") })
                    Tab(selected = activeTab == 1, onClick = { activeTab = 1 }, text = { Text("OCR Text (${ocrBlocks.size})") })
                }
            }

            if (activeTab == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val flags = page?.qualityFlags.orEmpty()
                    if (flags.isNotEmpty() && !isCropping) {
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

                    if (isCropping) {
                        Text(
                            text = "Drag the 4 corner handles to match the page edges, then tap Apply Crop.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        val bmp = previewBitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "Page preview",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (isCropping && editableQuad != null) {
                                DraggableCropOverlay(
                                    quad = editableQuad!!,
                                    imageWidth = bmp.width,
                                    imageHeight = bmp.height,
                                    onQuadChange = { editableQuad = it },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        if (isBusy) CircularProgressIndicator()
                    }

                    val activeProfile = page?.enhancementProfile ?: EnhancementProfile.ORIGINAL_COLOR

                    if (isCropping) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { editableQuad = PageQuad.fullFrame() },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Text("Full Page")
                            }
                            Button(
                                onClick = {
                                    val targetQuad = editableQuad ?: return@Button
                                    val curPage = page ?: return@Button
                                    if (isBusy) return@Button
                                    scope.launch {
                                        isBusy = true
                                        try {
                                            repository.updatePage(
                                                curPage.copy(cornersNormalized = targetQuad.serializeNormalized())
                                            )
                                            pipeline.processPage(
                                                pageId = pageId,
                                                profile = activeProfile,
                                                extraRotationDegrees = rotationOffset,
                                                conservativeMargin = 0f
                                            )
                                            isCropping = false
                                            showOriginal = false
                                            reloadTick++
                                            snackbarHost.showSnackbar("Crop updated.")
                                        } catch (e: Exception) {
                                            snackbarHost.showSnackbar(e.message ?: "Failed to apply crop.")
                                        } finally {
                                            isBusy = false
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .weight(1.2f)
                                    .height(48.dp)
                            ) {
                                Icon(Icons.Default.Check, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Apply Crop")
                            }
                        }
                    } else {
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
                                                reloadTick++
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val currentQuad = PageQuad.deserializeNormalized(page?.cornersNormalized)
                                        ?: PageQuad(
                                            topLeft = NormPoint(0.06f, 0.06f),
                                            topRight = NormPoint(0.94f, 0.06f),
                                            bottomRight = NormPoint(0.94f, 0.94f),
                                            bottomLeft = NormPoint(0.06f, 0.94f)
                                        )
                                    editableQuad = currentQuad
                                    isCropping = true
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Icon(Icons.Default.Crop, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Crop")
                            }

                            OutlinedButton(
                                onClick = {
                                    if (isBusy) return@OutlinedButton
                                    rotationOffset = (rotationOffset + 90) % 360
                                    scope.launch {
                                        isBusy = true
                                        try {
                                            pipeline.processPage(pageId, profile = activeProfile, extraRotationDegrees = rotationOffset)
                                            reloadTick++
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
                                Spacer(Modifier.width(4.dp))
                                Text("Rotate")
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
                                            reloadTick++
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
                                Spacer(Modifier.width(4.dp))
                                Text("Reset")
                            }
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

@Composable
private fun DraggableCropOverlay(
    quad: PageQuad,
    imageWidth: Int,
    imageHeight: Int,
    onQuadChange: (PageQuad) -> Unit,
    modifier: Modifier = Modifier
) {
    var activeCornerIndex by remember { mutableIntStateOf(-1) }
    var currentQuad by remember(quad) { mutableStateOf(quad) }

    Canvas(
        modifier = modifier.pointerInput(imageWidth, imageHeight) {
            detectDragGestures(
                onDragStart = { startOffset ->
                    val rect = computeFitRect(size.width.toFloat(), size.height.toFloat(), imageWidth, imageHeight)
                    val pts = currentQuad.points().map { pt ->
                        Offset(rect.left + pt.x * rect.width, rect.top + pt.y * rect.height)
                    }
                    var bestIdx = -1
                    var bestDist = Float.MAX_VALUE
                    pts.forEachIndexed { idx, p ->
                        val d = hypot(p.x - startOffset.x, p.y - startOffset.y)
                        if (d < bestDist) {
                            bestDist = d
                            bestIdx = idx
                        }
                    }
                    activeCornerIndex = if (bestDist <= 140f) bestIdx else -1
                },
                onDragEnd = { activeCornerIndex = -1 },
                onDragCancel = { activeCornerIndex = -1 },
                onDrag = { change, dragAmount ->
                    val idx = activeCornerIndex
                    if (idx < 0) return@detectDragGestures
                    change.consume()
                    val rect = computeFitRect(size.width.toFloat(), size.height.toFloat(), imageWidth, imageHeight)
                    if (rect.width <= 1f || rect.height <= 1f) return@detectDragGestures

                    val dx = dragAmount.x / rect.width
                    val dy = dragAmount.y / rect.height
                    val pts = currentQuad.points().toMutableList()
                    val old = pts[idx]
                    pts[idx] = NormPoint(
                        x = (old.x + dx).coerceIn(0f, 1f),
                        y = (old.y + dy).coerceIn(0f, 1f)
                    )
                    val candidate = PageQuad(pts[0], pts[1], pts[2], pts[3])
                    if (candidate.isConvex() && candidate.areaRatio() >= 0.04f) {
                        currentQuad = candidate
                        onQuadChange(candidate)
                    }
                }
            )
        }
    ) {
        val rect = computeFitRect(size.width, size.height, imageWidth, imageHeight)
        val tl = Offset(rect.left + quad.topLeft.x * rect.width, rect.top + quad.topLeft.y * rect.height)
        val tr = Offset(rect.left + quad.topRight.x * rect.width, rect.top + quad.topRight.y * rect.height)
        val br = Offset(rect.left + quad.bottomRight.x * rect.width, rect.top + quad.bottomRight.y * rect.height)
        val bl = Offset(rect.left + quad.bottomLeft.x * rect.width, rect.top + quad.bottomLeft.y * rect.height)

        val accent = Color(0xFF10B981)
        val path = Path().apply {
            moveTo(tl.x, tl.y)
            lineTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(bl.x, bl.y)
            close()
        }
        drawPath(path, color = accent.copy(alpha = 0.18f))
        drawPath(path, color = accent, style = Stroke(width = 3.dp.toPx()))

        listOf(tl, tr, br, bl).forEachIndexed { idx, pt ->
            val radius = if (idx == activeCornerIndex) 16.dp.toPx() else 12.dp.toPx()
            drawCircle(color = accent, radius = radius, center = pt)
            drawCircle(color = Color.White, radius = radius, center = pt, style = Stroke(width = 3.dp.toPx()))
        }
    }
}

private data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float)

private fun computeFitRect(viewW: Float, viewH: Float, imgW: Int, imgH: Int): FitRect {
    if (viewW <= 0f || viewH <= 0f || imgW <= 0 || imgH <= 0) {
        return FitRect(0f, 0f, viewW, viewH)
    }
    val imgAspect = imgW.toFloat() / imgH.toFloat()
    val viewAspect = viewW / viewH
    val drawW: Float
    val drawH: Float
    if (viewAspect > imgAspect) {
        drawH = viewH
        drawW = drawH * imgAspect
    } else {
        drawW = viewW
        drawH = drawW / imgAspect
    }
    return FitRect(
        left = (viewW - drawW) * 0.5f,
        top = (viewH - drawH) * 0.5f,
        width = drawW,
        height = drawH
    )
}

private fun decodeExifUprightPreview(path: String, maxLongSide: Int, extraRotation: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val maxDim = max(bounds.outWidth, bounds.outHeight)
    if (maxDim <= 0) return null
    var sample = 1
    while (maxDim / (sample * 2) >= maxLongSide) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val raw = BitmapFactory.decodeFile(path, opts) ?: return null

    val exifDeg = runCatching {
        when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    val totalRot = ((exifDeg + extraRotation) % 360 + 360) % 360
    if (totalRot == 0) return raw

    val matrix = Matrix().apply { postRotate(totalRot.toFloat()) }
    val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
    if (rotated !== raw) raw.recycle()
    return rotated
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
