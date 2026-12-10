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
import androidx.compose.material.icons.filled.AutoFixHigh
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
import kotlin.math.roundToInt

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
                            text = "Drag any corner (with zoom loupe) or edge bar to match the page borders.",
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
                                    bitmap = bmp,
                                    quad = editableQuad!!,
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (isBusy) return@OutlinedButton
                                    scope.launch {
                                        isBusy = true
                                        try {
                                            val detected = pipeline.autoDetectCorners(pageId, extraRotationDegrees = rotationOffset)
                                            if (detected != null) {
                                                editableQuad = detected
                                                snackbarHost.showSnackbar("Auto-detected page edges.")
                                            } else {
                                                snackbarHost.showSnackbar("Could not find clear edges — drag corners manually.")
                                            }
                                        } finally {
                                            isBusy = false
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Icon(Icons.Default.AutoFixHigh, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Auto")
                            }

                            OutlinedButton(
                                onClick = { editableQuad = PageQuad.fullFrame() },
                                modifier = Modifier
                                    .weight(0.9f)
                                    .height(48.dp)
                            ) {
                                Text("Full")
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
                                                conservativeMargin = 0f,
                                                skipAutoRedetect = true
                                            )
                                            isCropping = false
                                            showOriginal = false
                                            reloadTick++
                                            snackbarHost.showSnackbar("Crop applied.")
                                        } catch (e: Exception) {
                                            snackbarHost.showSnackbar(e.message ?: "Failed to apply crop.")
                                        } finally {
                                            isBusy = false
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .weight(1.3f)
                                    .height(48.dp)
                            ) {
                                Icon(Icons.Default.Check, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Apply")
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
                                                pipeline.processPage(
                                                    pageId = pageId,
                                                    profile = profile,
                                                    extraRotationDegrees = rotationOffset,
                                                    skipAutoRedetect = page?.processedPath != null
                                                )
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
                                            pipeline.processPage(
                                                pageId = pageId,
                                                profile = activeProfile,
                                                extraRotationDegrees = rotationOffset,
                                                skipAutoRedetect = false
                                            )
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

/**
 * Interactive 4-corner + 4-edge-midpoint cropper with a floating 2.5x zoom loupe
 * so fingertips never block exact corner placement.
 *
 * activeHandle:
 *   0..3 = TL, TR, BR, BL corners
 *   4..7 = Top, Right, Bottom, Left edge midpoints
 */
@Composable
private fun DraggableCropOverlay(
    bitmap: ImageBitmap,
    quad: PageQuad,
    onQuadChange: (PageQuad) -> Unit,
    modifier: Modifier = Modifier
) {
    val imageWidth = bitmap.width
    val imageHeight = bitmap.height
    var activeHandle by remember { mutableIntStateOf(-1) }
    var currentQuad by remember(quad) { mutableStateOf(quad) }

    Canvas(
        modifier = modifier.pointerInput(imageWidth, imageHeight) {
            detectDragGestures(
                onDragStart = { startOffset ->
                    val rect = computeFitRect(size.width.toFloat(), size.height.toFloat(), imageWidth, imageHeight)
                    val corners = currentQuad.points().map { pt ->
                        Offset(rect.left + pt.x * rect.width, rect.top + pt.y * rect.height)
                    }
                    val mids = List(4) { i ->
                        val a = corners[i]
                        val b = corners[(i + 1) % 4]
                        Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                    }
                    val allHandles = corners + mids
                    var bestIdx = -1
                    var bestDist = Float.MAX_VALUE
                    allHandles.forEachIndexed { idx, p ->
                        val d = hypot(p.x - startOffset.x, p.y - startOffset.y)
                        // Slightly prefer corners when equally close
                        val adjusted = if (idx < 4) d * 0.92f else d
                        if (adjusted < bestDist) {
                            bestDist = adjusted
                            bestIdx = idx
                        }
                    }
                    activeHandle = if (bestDist <= 140f) bestIdx else -1
                },
                onDragEnd = { activeHandle = -1 },
                onDragCancel = { activeHandle = -1 },
                onDrag = { change, dragAmount ->
                    val idx = activeHandle
                    if (idx < 0) return@detectDragGestures
                    change.consume()
                    val rect = computeFitRect(size.width.toFloat(), size.height.toFloat(), imageWidth, imageHeight)
                    if (rect.width <= 1f || rect.height <= 1f) return@detectDragGestures

                    val dx = dragAmount.x / rect.width
                    val dy = dragAmount.y / rect.height
                    val pts = currentQuad.points().toMutableList()
                    if (idx < 4) {
                        val old = pts[idx]
                        pts[idx] = NormPoint(
                            x = (old.x + dx).coerceIn(0f, 1f),
                            y = (old.y + dy).coerceIn(0f, 1f)
                        )
                    } else {
                        val edgeIdx = idx - 4
                        val aIdx = edgeIdx
                        val bIdx = (edgeIdx + 1) % 4
                        pts[aIdx] = NormPoint(
                            x = (pts[aIdx].x + dx).coerceIn(0f, 1f),
                            y = (pts[aIdx].y + dy).coerceIn(0f, 1f)
                        )
                        pts[bIdx] = NormPoint(
                            x = (pts[bIdx].x + dx).coerceIn(0f, 1f),
                            y = (pts[bIdx].y + dy).coerceIn(0f, 1f)
                        )
                    }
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
        val corners = listOf(
            Offset(rect.left + quad.topLeft.x * rect.width, rect.top + quad.topLeft.y * rect.height),
            Offset(rect.left + quad.topRight.x * rect.width, rect.top + quad.topRight.y * rect.height),
            Offset(rect.left + quad.bottomRight.x * rect.width, rect.top + quad.bottomRight.y * rect.height),
            Offset(rect.left + quad.bottomLeft.x * rect.width, rect.top + quad.bottomLeft.y * rect.height)
        )

        val accent = Color(0xFF10B981)
        val path = Path().apply {
            moveTo(corners[0].x, corners[0].y)
            lineTo(corners[1].x, corners[1].y)
            lineTo(corners[2].x, corners[2].y)
            lineTo(corners[3].x, corners[3].y)
            close()
        }
        drawPath(path, color = accent.copy(alpha = 0.14f))
        drawPath(path, color = accent, style = Stroke(width = 3.dp.toPx()))

        // Edge midpoint handles
        for (e in 0 until 4) {
            val a = corners[e]
            val b = corners[(e + 1) % 4]
            val mid = Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
            val isEdgeActive = activeHandle == e + 4
            val r = if (isEdgeActive) 9.dp.toPx() else 6.5.dp.toPx()
            drawCircle(color = Color.White, radius = r, center = mid)
            drawCircle(color = accent, radius = r, center = mid, style = Stroke(width = 2.5.dp.toPx()))
        }

        // Corner handles
        corners.forEachIndexed { idx, pt ->
            val radius = if (idx == activeHandle) 15.dp.toPx() else 12.dp.toPx()
            drawCircle(color = accent, radius = radius, center = pt)
            drawCircle(color = Color.White, radius = radius, center = pt, style = Stroke(width = 3.dp.toPx()))
        }

        // 2.5x Magnifier Loupe when dragging a corner handle
        if (activeHandle in 0..3) {
            val normPt = quad.points()[activeHandle]
            val screenPt = corners[activeHandle]
            val loupeRadius = 56.dp.toPx()
            val loupeCenterX = screenPt.x.coerceIn(loupeRadius + 12f, size.width - loupeRadius - 12f)
            val preferredY = screenPt.y - loupeRadius * 2.1f
            val loupeCenterY = if (preferredY > loupeRadius + 12f) {
                preferredY
            } else {
                (screenPt.y + loupeRadius * 2.1f).coerceAtMost(size.height - loupeRadius - 12f)
            }
            val loupeCenter = Offset(loupeCenterX, loupeCenterY)

            val cropHalf = (max(imageWidth, imageHeight) * 0.08f).roundToInt().coerceIn(28, 120)
            val cxImg = (normPt.x * (imageWidth - 1)).roundToInt()
            val cyImg = (normPt.y * (imageHeight - 1)).roundToInt()
            val srcLeft = (cxImg - cropHalf).coerceIn(0, max(0, imageWidth - 2))
            val srcTop = (cyImg - cropHalf).coerceIn(0, max(0, imageHeight - 2))
            val srcW = (cropHalf * 2).coerceAtMost(imageWidth - srcLeft).coerceAtLeast(1)
            val srcH = (cropHalf * 2).coerceAtMost(imageHeight - srcTop).coerceAtLeast(1)

            val clipCircle = Path().apply {
                addOval(
                    Rect(
                        loupeCenter.x - loupeRadius,
                        loupeCenter.y - loupeRadius,
                        loupeCenter.x + loupeRadius,
                        loupeCenter.y + loupeRadius
                    )
                )
            }
            clipPath(clipCircle) {
                drawImage(
                    image = bitmap,
                    srcOffset = IntOffset(srcLeft, srcTop),
                    srcSize = IntSize(srcW, srcH),
                    dstOffset = IntOffset(
                        (loupeCenter.x - loupeRadius).roundToInt(),
                        (loupeCenter.y - loupeRadius).roundToInt()
                    ),
                    dstSize = IntSize((loupeRadius * 2).roundToInt(), (loupeRadius * 2).roundToInt())
                )
                // Crosshair inside loupe
                val cross = 14.dp.toPx()
                drawLine(
                    color = accent,
                    start = Offset(loupeCenter.x - cross, loupeCenter.y),
                    end = Offset(loupeCenter.x + cross, loupeCenter.y),
                    strokeWidth = 2.dp.toPx()
                )
                drawLine(
                    color = accent,
                    start = Offset(loupeCenter.x, loupeCenter.y - cross),
                    end = Offset(loupeCenter.x, loupeCenter.y + cross),
                    strokeWidth = 2.dp.toPx()
                )
            }
            drawCircle(
                color = Color.White,
                radius = loupeRadius,
                center = loupeCenter,
                style = Stroke(width = 3.dp.toPx())
            )
            drawCircle(
                color = accent,
                radius = loupeRadius + 2.dp.toPx(),
                center = loupeCenter,
                style = Stroke(width = 2.dp.toPx())
            )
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
