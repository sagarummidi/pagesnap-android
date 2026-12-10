package com.pagesnap.scanner.feature.editor

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.model.QualityFlag
import com.pagesnap.scanner.core.data.model.ScanMode
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.ocr.BlockStructureClassifier
import com.pagesnap.scanner.core.ocr.OcrPipeline
import com.pagesnap.scanner.core.storage.BookMetadataStore
import com.pagesnap.scanner.core.vision.NormPoint
import com.pagesnap.scanner.core.vision.PageProcessingPipeline
import com.pagesnap.scanner.core.vision.PageQuad
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
    onBack: () -> Unit,
    onRetakeWithCamera: (documentId: String, targetPageId: String, mode: ScanMode) -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val snackbarHost = remember { SnackbarHostState() }

    // Active page ID can change seamlessly via Left/Right swipe or < / > buttons
    var activePageId by rememberSaveable(pageId) { mutableStateOf(pageId) }
    val page by repository.observePage(activePageId).collectAsState(initial = null)
    val docId = page?.documentId
    val docPages by remember(docId) {
        if (docId != null) repository.observePages(docId) else flowOf(emptyList())
    }.collectAsState(initial = emptyList())
    val ocrBlocks by remember(activePageId) {
        repository.observeOcrBlocks(activePageId)
    }.collectAsState(initial = emptyList())

    val currentIndex = remember(docPages, activePageId) {
        docPages.indexOfFirst { it.id == activePageId }
    }
    val totalPages = docPages.size
    val canGoPrev = currentIndex > 0
    val canGoNext = currentIndex in 0 until (totalPages - 1)

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Image, 1 = OCR Text
    var showOriginal by remember { mutableStateOf(false) }
    var isCropping by remember { mutableStateOf(false) }
    var editableQuad by remember { mutableStateOf<PageQuad?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var busyMessage by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }

    // Dialog states
    var pendingProfileForDialog by remember { mutableStateOf<EnhancementProfile?>(null) }
    var showReplaceDialog by remember { mutableStateOf(false) }
    var isBookmarked by remember(activePageId) { mutableStateOf(BookMetadataStore.isBookmarked(context, activePageId)) }
    var pageNoteText by remember(activePageId) { mutableStateOf(BookMetadataStore.getNote(context, activePageId)) }
    var showNoteDialog by remember { mutableStateOf(false) }
    var noteDraft by remember { mutableStateOf("") }

    var zoomScale by remember(activePageId) { mutableFloatStateOf(1f) }
    var panOffset by remember(activePageId) { mutableStateOf(Offset.Zero) }

    fun switchToPage(target: Page) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        activePageId = target.id
        showOriginal = false
        isCropping = false
        editableQuad = null
    }

    // Auto-process freshly retaken/replaced page when returning from camera
    LaunchedEffect(activePageId, page?.processingStatus, page?.captureTimestampEpochMs) {
        val cur = page ?: return@LaunchedEffect
        if (cur.processingStatus == ProcessingStage.CAPTURED && !isBusy) {
            isBusy = true
            busyMessage = "Enhancing new scan..."
            try {
                pipeline.processPage(
                    pageId = cur.id,
                    profile = cur.enhancementProfile,
                    extraRotationDegrees = 0,
                    skipAutoRedetect = false
                )
                reloadTick++
            } catch (_: Exception) {
                // Keep original visible if enhancement fails
            } finally {
                isBusy = false
                busyMessage = null
            }
        }
    }

    val replaceFromGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val cur = page ?: return@rememberLauncherForActivityResult
        scope.launch {
            isBusy = true
            busyMessage = "Replacing page..."
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    repository.replaceOriginalPage(
                        pageId = cur.id,
                        inputStream = stream
                    )
                }
                pipeline.processPage(
                    pageId = cur.id,
                    profile = cur.enhancementProfile,
                    extraRotationDegrees = 0,
                    skipAutoRedetect = false
                )
                showOriginal = false
                isCropping = false
                reloadTick++
                snackbarHost.showSnackbar("Page ${cur.pageIndex + 1} replaced in place.")
            } catch (e: Exception) {
                snackbarHost.showSnackbar(e.message ?: "Could not replace image.")
            } finally {
                isBusy = false
                busyMessage = null
            }
        }
    }

    val savedRotation = page?.rotationDegrees ?: 0
    val useOriginalSource = isCropping || showOriginal || page?.processedPath == null
    val displayPath = if (useOriginalSource) page?.originalPath else page?.processedPath

    val previewBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        activePageId,
        displayPath,
        page?.processingStatus,
        page?.captureTimestampEpochMs,
        useOriginalSource,
        savedRotation,
        reloadTick
    ) {
        value = withContext(dispatchers.io) {
            val path = displayPath ?: return@withContext null
            ExifBitmapDecoder.decodeUprightBounded(
                file = File(path),
                maxLongSide = 1280,
                extraRotationDegrees = if (useOriginalSource) savedRotation else 0
            )?.asImageBitmap()
        }
    }

    val canSplitSpread = (page?.isSpread == true) ||
        ((page?.width ?: 0) > (page?.height ?: 1) * 1.15f)

    // Dialog: Apply selected effect to This Page Only vs All Pages
    val dialogProfile = pendingProfileForDialog
    if (dialogProfile != null && docId != null) {
        val pageNum = (page?.pageIndex ?: 0) + 1
        AlertDialog(
            onDismissRequest = { pendingProfileForDialog = null },
            title = { Text("Apply ${profileLabel(dialogProfile)}") },
            text = {
                Text("Apply this effect only to Page $pageNum, or to all $totalPages pages in this document?")
            },
            confirmButton = {
                Button(onClick = {
                    val chosen = dialogProfile
                    pendingProfileForDialog = null
                    showOriginal = false
                    scope.launch {
                        isBusy = true
                        busyMessage = "Applying ${profileLabel(chosen)} (1/$totalPages)..."
                        try {
                            val count = pipeline.applyProfileToDocument(docId, chosen) { done, total ->
                                busyMessage = "Applying ${profileLabel(chosen)} ($done/$total)..."
                            }
                            reloadTick++
                            snackbarHost.showSnackbar("Applied ${profileLabel(chosen)} to all $count pages.")
                        } catch (e: Exception) {
                            snackbarHost.showSnackbar(e.message ?: "Failed to apply effect to all pages.")
                        } finally {
                            isBusy = false
                            busyMessage = null
                        }
                    }
                }) {
                    Text("All Pages ($totalPages)")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { pendingProfileForDialog = null }) {
                        Text("Cancel")
                    }
                    OutlinedButton(onClick = {
                        val chosen = dialogProfile
                        pendingProfileForDialog = null
                        showOriginal = false
                        scope.launch {
                            isBusy = true
                            busyMessage = "Applying ${profileLabel(chosen)}..."
                            try {
                                pipeline.processPage(
                                    pageId = activePageId,
                                    profile = chosen,
                                    extraRotationDegrees = savedRotation,
                                    skipAutoRedetect = page?.processedPath != null
                                )
                                reloadTick++
                            } catch (e: Exception) {
                                snackbarHost.showSnackbar(e.message ?: "Enhancement failed.")
                            } finally {
                                isBusy = false
                                busyMessage = null
                            }
                        }
                    }) {
                        Text("This Page")
                    }
                }
            }
        )
    }

    if (showNoteDialog) {
        AlertDialog(
            onDismissRequest = { showNoteDialog = false },
            title = { Text("Note for Page ${(page?.pageIndex ?: 0) + 1}") },
            text = {
                OutlinedTextField(
                    value = noteDraft,
                    onValueChange = { noteDraft = it },
                    label = { Text("Add a study note, reminder, or reference") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    BookMetadataStore.setNote(context, activePageId, noteDraft)
                    pageNoteText = noteDraft.trim()
                    showNoteDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showNoteDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Dialog: Retake with Camera or Replace from Gallery (in the exact same position)
    if (showReplaceDialog && page != null) {
        val cur = page!!
        AlertDialog(
            onDismissRequest = { showReplaceDialog = false },
            title = { Text("Replace Page ${cur.pageIndex + 1}") },
            text = {
                Text("Retake with the camera or pick a photo from gallery. It will replace Page ${cur.pageIndex + 1} in the exact same position.")
            },
            confirmButton = {
                Button(onClick = {
                    showReplaceDialog = false
                    val mode = if (cur.isSpread) ScanMode.DOUBLE_PAGE_BOOK else ScanMode.SINGLE_PAGE
                    onRetakeWithCamera(cur.documentId, cur.id, mode)
                }) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Retake Camera")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { showReplaceDialog = false }) {
                        Text("Cancel")
                    }
                    OutlinedButton(onClick = {
                        showReplaceDialog = false
                        replaceFromGalleryLauncher.launch("image/*")
                    }) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Gallery")
                    }
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val idx = (page?.pageIndex ?: 0) + 1
                    val countPart = if (totalPages > 1) " / $totalPages" else ""
                    val suffix = when {
                        isCropping -> " (Crop)"
                        showOriginal -> " (Original)"
                        else -> ""
                    }
                    Text("Page $idx$countPart$suffix")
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
                            val next = !isBookmarked
                            isBookmarked = next
                            BookMetadataStore.setBookmarked(context, activePageId, next)
                            scope.launch {
                                snackbarHost.showSnackbar(if (next) "Page bookmarked." else "Bookmark removed.")
                            }
                        }) {
                            Icon(
                                imageVector = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = "Toggle bookmark",
                                tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(onClick = {
                            noteDraft = pageNoteText
                            showNoteDialog = true
                        }) {
                            Icon(
                                imageVector = Icons.Default.EditNote,
                                contentDescription = "Page note",
                                tint = if (pageNoteText.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(onClick = {
                            if (!isBusy) showReplaceDialog = true
                        }) {
                            Icon(Icons.Default.CameraAlt, contentDescription = "Retake or replace page")
                        }
                        if (canSplitSpread) {
                            IconButton(onClick = {
                                if (isBusy) return@IconButton
                                scope.launch {
                                    isBusy = true
                                    busyMessage = "Splitting spread..."
                                    try {
                                        pipeline.splitSpreadPage(activePageId)
                                        reloadTick++
                                        snackbarHost.showSnackbar("Split 2-page spread into Left & Right pages.")
                                    } catch (e: Exception) {
                                        snackbarHost.showSnackbar(e.message ?: "Could not split spread.")
                                    } finally {
                                        isBusy = false
                                        busyMessage = null
                                    }
                                }
                            }) {
                                Icon(Icons.Default.CallSplit, contentDescription = "Split 2-page spread")
                            }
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

                // Quick page switcher strip when document has multiple pages
                if (totalPages > 1) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            IconButton(
                                onClick = { if (canGoPrev) switchToPage(docPages[currentIndex - 1]) },
                                enabled = canGoPrev && !isBusy
                            ) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page")
                            }
                            Text(
                                text = "Swipe left or right · Page ${currentIndex + 1} of $totalPages",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            IconButton(
                                onClick = { if (canGoNext) switchToPage(docPages[currentIndex + 1]) },
                                enabled = canGoNext && !isBusy
                            ) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page")
                            }
                        }
                    }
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

                    // Studio Darkroom Preview with Double-Tap / Pinch-to-Zoom & Left/Right Page Swipe
                    var swipeTotalX by remember(activePageId) { mutableFloatStateOf(0f) }
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(18.dp))
                                .then(
                                    if (!isCropping) {
                                        Modifier
                                            .pointerInput(activePageId) {
                                                detectTapGestures(
                                                    onDoubleTap = {
                                                        if (zoomScale > 1.1f) {
                                                            zoomScale = 1f
                                                            panOffset = Offset.Zero
                                                        } else {
                                                            zoomScale = 2.4f
                                                            panOffset = Offset.Zero
                                                        }
                                                    }
                                                )
                                            }
                                            .then(
                                                if (zoomScale > 1.05f) {
                                                    Modifier.pointerInput(activePageId, zoomScale) {
                                                        detectTransformGestures { _, pan, zoom, _ ->
                                                            val nextScale = (zoomScale * zoom).coerceIn(1f, 4f)
                                                            zoomScale = nextScale
                                                            if (nextScale <= 1.05f) {
                                                                panOffset = Offset.Zero
                                                            } else {
                                                                val maxX = size.width * (nextScale - 1f) / 2f
                                                                val maxY = size.height * (nextScale - 1f) / 2f
                                                                panOffset = Offset(
                                                                    x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                                                    y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                                                                )
                                                            }
                                                        }
                                                    }
                                                } else if (totalPages > 1) {
                                                    Modifier.pointerInput(activePageId, docPages, isBusy) {
                                                        detectHorizontalDragGestures(
                                                            onDragStart = { swipeTotalX = 0f },
                                                            onHorizontalDrag = { _, dragAmount ->
                                                                swipeTotalX += dragAmount
                                                            },
                                                            onDragEnd = {
                                                                if (!isBusy) {
                                                                    if (swipeTotalX < -90f && canGoNext) {
                                                                        switchToPage(docPages[currentIndex + 1])
                                                                    } else if (swipeTotalX > 90f && canGoPrev) {
                                                                        switchToPage(docPages[currentIndex - 1])
                                                                    }
                                                                }
                                                                swipeTotalX = 0f
                                                            },
                                                            onDragCancel = { swipeTotalX = 0f }
                                                        )
                                                    }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                    } else {
                                        Modifier
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            val bmp = previewBitmap
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp,
                                    contentDescription = "Page preview",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(if (isCropping) 0.dp else 8.dp)
                                        .graphicsLayer(
                                            scaleX = if (isCropping) 1f else zoomScale,
                                            scaleY = if (isCropping) 1f else zoomScale,
                                            translationX = if (isCropping) 0f else panOffset.x,
                                            translationY = if (isCropping) 0f else panOffset.y
                                        )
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
                            if (!isCropping && zoomScale > 1.05f) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = Color(0xCC0F172A),
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(10.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable {
                                            zoomScale = 1f
                                            panOffset = Offset.Zero
                                        }
                                ) {
                                    Text(
                                        text = String.format("%.1f× · Reset", zoomScale),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        if (isBusy) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                                shape = MaterialTheme.shapes.medium
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator()
                                    if (!busyMessage.isNullOrBlank()) {
                                        Text(
                                            text = busyMessage!!,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                }
                            }
                        }
                        }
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
                                        busyMessage = "Detecting edges..."
                                        try {
                                            val detected = pipeline.autoDetectCorners(activePageId, extraRotationDegrees = savedRotation)
                                            if (detected != null) {
                                                editableQuad = detected
                                                snackbarHost.showSnackbar("Auto-detected page edges.")
                                            } else {
                                                snackbarHost.showSnackbar("Could not find clear edges — drag corners manually.")
                                            }
                                        } finally {
                                            isBusy = false
                                            busyMessage = null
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
                                        busyMessage = "Applying crop..."
                                        try {
                                            repository.updatePage(
                                                curPage.copy(cornersNormalized = targetQuad.serializeNormalized())
                                            )
                                            pipeline.processPage(
                                                pageId = activePageId,
                                                profile = activeProfile,
                                                extraRotationDegrees = savedRotation,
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
                                            busyMessage = null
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
                        // Enhancement Effect Filter Chips — asks "This Page" vs "All Pages" when > 1 page
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(EnhancementProfile.entries) { profile ->
                                FilterChip(
                                    selected = activeProfile == profile && !showOriginal,
                                    onClick = {
                                        if (isBusy) return@FilterChip
                                        if (totalPages > 1) {
                                            pendingProfileForDialog = profile
                                        } else {
                                            showOriginal = false
                                            scope.launch {
                                                isBusy = true
                                                busyMessage = "Applying ${profileLabel(profile)}..."
                                                try {
                                                    pipeline.processPage(
                                                        pageId = activePageId,
                                                        profile = profile,
                                                        extraRotationDegrees = savedRotation,
                                                        skipAutoRedetect = page?.processedPath != null
                                                    )
                                                    reloadTick++
                                                } catch (e: Exception) {
                                                    snackbarHost.showSnackbar(e.message ?: "Enhancement failed.")
                                                } finally {
                                                    isBusy = false
                                                    busyMessage = null
                                                }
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
                                    val nextRotation = (savedRotation + 90) % 360
                                    scope.launch {
                                        isBusy = true
                                        busyMessage = "Rotating..."
                                        try {
                                            pipeline.processPage(
                                                pageId = activePageId,
                                                profile = activeProfile,
                                                extraRotationDegrees = nextRotation,
                                                skipAutoRedetect = false
                                            )
                                            reloadTick++
                                        } finally {
                                            isBusy = false
                                            busyMessage = null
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
                                    if (!isBusy) showReplaceDialog = true
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Icon(Icons.Default.CameraAlt, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Retake")
                            }

                            IconButton(
                                onClick = {
                                    if (isBusy) return@IconButton
                                    scope.launch {
                                        isBusy = true
                                        busyMessage = "Resetting..."
                                        try {
                                            pipeline.resetToOriginal(activePageId)
                                            showOriginal = false
                                            reloadTick++
                                            snackbarHost.showSnackbar("Reset to untouched original.")
                                        } finally {
                                            isBusy = false
                                            busyMessage = null
                                        }
                                    }
                                }
                            ) {
                                Icon(Icons.Default.RestartAlt, contentDescription = "Reset to original")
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
                                busyMessage = "Running OCR..."
                                try {
                                    val res = ocrPipeline.recognizePage(activePageId)
                                    snackbarHost.showSnackbar("Recognized ${res.blocks.size} text block(s).")
                                } catch (e: Exception) {
                                    snackbarHost.showSnackbar("OCR failed — you can retry safely.")
                                } finally {
                                    isBusy = false
                                    busyMessage = null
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

        for (e in 0 until 4) {
            val a = corners[e]
            val b = corners[(e + 1) % 4]
            val mid = Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
            val isEdgeActive = activeHandle == e + 4
            val r = if (isEdgeActive) 9.dp.toPx() else 6.5.dp.toPx()
            drawCircle(color = Color.White, radius = r, center = mid)
            drawCircle(color = accent, radius = r, center = mid, style = Stroke(width = 2.5.dp.toPx()))
        }

        corners.forEachIndexed { idx, pt ->
            val radius = if (idx == activeHandle) 15.dp.toPx() else 12.dp.toPx()
            drawCircle(color = accent, radius = radius, center = pt)
            drawCircle(color = Color.White, radius = radius, center = pt, style = Stroke(width = 3.dp.toPx()))
        }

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

private fun profileLabel(profile: EnhancementProfile): String = when (profile) {
    EnhancementProfile.ORIGINAL_COLOR -> "Original Color"
    EnhancementProfile.BOOK_CLEAN -> "Book Clean"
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
