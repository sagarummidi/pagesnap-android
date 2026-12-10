package com.pagesnap.scanner.feature.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pagesnap.scanner.core.camera.CameraFrameExtractor
import com.pagesnap.scanner.core.camera.CaptureConfig
import com.pagesnap.scanner.core.camera.CaptureController
import com.pagesnap.scanner.core.camera.CaptureState
import com.pagesnap.scanner.core.camera.CaptureUiSnapshot
import com.pagesnap.scanner.core.common.ErrorCode
import com.pagesnap.scanner.core.common.ExifBitmapDecoder
import com.pagesnap.scanner.core.common.SafeLogger
import com.pagesnap.scanner.core.data.model.ScanMode
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.vision.IdCardComposer
import com.pagesnap.scanner.core.vision.PageQuad
import java.io.ByteArrayInputStream
import com.pagesnap.scanner.core.vision.YPlanePageDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Composable
fun CameraScannerScreen(
    documentId: String,
    initialMode: ScanMode,
    repository: DocumentRepository,
    onBack: () -> Unit,
    onFinishToReview: (String) -> Unit,
    replacePageId: String? = null,
    onPageReplaced: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val snackbarHost = remember { SnackbarHostState() }

    val pages by repository.observePages(documentId).collectAsState(initial = emptyList())
    var scanMode by remember { mutableStateOf(initialMode) }
    var autoCapture by remember { mutableStateOf(true) }
    var isSessionPaused by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var hasFlashUnit by remember { mutableStateOf(false) }
    var cameraErrorText by remember { mutableStateOf<String?>(null) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var focusRingOffset by remember { mutableStateOf<Offset?>(null) }
    var idCardFrontFile by remember { mutableStateOf<File?>(null) }
    var analysisMs by remember { mutableFloatStateOf(0f) }
    var analysisFrameWidth by remember { mutableIntStateOf(3) }
    var analysisFrameHeight by remember { mutableIntStateOf(4) }

    val scanModeRef = remember { AtomicReference(initialMode) }
    LaunchedEffect(scanMode) { scanModeRef.set(scanMode) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionDeniedOnce by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) permissionDeniedOnce = true
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                var added = 0
                for (uri in uris) {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        if (replacePageId != null) {
                            repository.replaceOriginalPage(
                                pageId = replacePageId,
                                inputStream = stream,
                                isSpread = scanMode == ScanMode.DOUBLE_PAGE_BOOK
                            )
                            added++
                            onPageReplaced?.invoke()
                            return@launch
                        } else {
                            repository.importOriginalPage(
                                documentId = documentId,
                                inputStream = stream,
                                isSpread = scanMode == ScanMode.DOUBLE_PAGE_BOOK
                            )
                            added++
                        }
                    }
                }
                snackbarHost.showSnackbar("Imported $added page(s).")
            } catch (e: Exception) {
                snackbarHost.showSnackbar(e.message ?: "Could not import image.")
            }
        }
    }

    val controller = remember { CaptureController(CaptureConfig(autoCaptureEnabled = true)) }
    LaunchedEffect(autoCapture, isSessionPaused) {
        controller.updateConfig(CaptureConfig(autoCaptureEnabled = autoCapture && !isSessionPaused))
    }

    var uiSnapshot by remember {
        mutableStateOf(
            CaptureUiSnapshot(
                state = CaptureState.SEARCHING,
                guidance = "Hold steady (1s) to capture",
                smoothedQuad = null,
                gutter = null,
                stabilityProgress = 0f,
                shouldTriggerAutoCapture = false,
                qualityFlags = emptySet()
            )
        )
    }

    var lastAnalyzedHash by remember { mutableStateOf<Long?>(null) }
    val captureInFlight = remember { AtomicBoolean(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var imageCaptureUseCase by remember { mutableStateOf<ImageCapture?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdown()
            captureExecutor.shutdown()
            idCardFrontFile?.delete()
        }
    }

    LaunchedEffect(showShutterFlash) {
        if (showShutterFlash) {
            delay(140)
            showShutterFlash = false
        }
    }

    LaunchedEffect(focusRingOffset) {
        if (focusRingOffset != null) {
            delay(750)
            focusRingOffset = null
        }
    }

    val lastCapturedPage = pages.lastOrNull()
    val lastThumbPath = lastCapturedPage?.thumbnailPath ?: lastCapturedPage?.processedPath ?: lastCapturedPage?.originalPath
    val lastThumbBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        lastThumbPath,
        pages.size
    ) {
        value = if (lastThumbPath.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                ExifBitmapDecoder.decodeUprightBounded(File(lastThumbPath), maxLongSide = 140)?.asImageBitmap()
            }
        }
    }

    fun triggerFullResCapture(isAuto: Boolean, triggeredHash: Long? = null) {
        val capture = imageCaptureUseCase ?: return
        if (!captureInFlight.compareAndSet(false, true)) return

        val snapshotQuad = controller.currentQuad()
        val snapshotHash = triggeredHash ?: lastAnalyzedHash
        val snapshotFlags = uiSnapshot.qualityFlags
        val currentMode = scanModeRef.get()
        controller.onCaptureStarted()
        uiSnapshot = uiSnapshot.copy(state = CaptureState.CAPTURING, guidance = "Capturing...")

        val tmpFile = File(context.cacheDir, "cap_${System.nanoTime()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tmpFile).build()

        capture.takePicture(
            outputOptions,
            captureExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    scope.launch {
                        try {
                            if (currentMode == ScanMode.ID_CARD && replacePageId == null) {
                                val existingFront = idCardFrontFile
                                if (existingFront == null) {
                                    // Step 1/2: Save Front side and prompt to flip for Back side
                                    idCardFrontFile = tmpFile
                                    showShutterFlash = true
                                    runCatching { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
                                    captureInFlight.set(false)
                                    controller.onCaptureCompleted(snapshotHash, System.currentTimeMillis())
                                    snackbarHost.showSnackbar("Front captured! Now flip ID card and hold for Back.")
                                    return@launch
                                } else {
                                    // Step 2/2: Stitch Front + Back onto a single crisp A4 page
                                    val a4Bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                        IdCardComposer.composeFrontAndBackToA4Jpeg(existingFront, tmpFile)
                                    }
                                    existingFront.delete()
                                    tmpFile.delete()
                                    idCardFrontFile = null
                                    repository.importOriginalPage(
                                        documentId = documentId,
                                        inputStream = ByteArrayInputStream(a4Bytes),
                                        isSpread = false,
                                        cornersNormalized = PageQuad.fullFrame().serializeNormalized()
                                    )
                                    showShutterFlash = true
                                    runCatching { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
                                    captureInFlight.set(false)
                                    controller.onCaptureCompleted(snapshotHash, System.currentTimeMillis())
                                    delay(160)
                                    onFinishToReview(documentId)
                                    return@launch
                                }
                            }
                            FileInputStream(tmpFile).use { fis ->
                                if (replacePageId != null) {
                                    repository.replaceOriginalPage(
                                        pageId = replacePageId,
                                        inputStream = fis,
                                        isSpread = currentMode == ScanMode.DOUBLE_PAGE_BOOK,
                                        cornersNormalized = snapshotQuad?.serializeNormalized(),
                                        qualityFlags = snapshotFlags
                                    )
                                } else {
                                    repository.importOriginalPage(
                                        documentId = documentId,
                                        inputStream = fis,
                                        isSpread = currentMode == ScanMode.DOUBLE_PAGE_BOOK,
                                        cornersNormalized = snapshotQuad?.serializeNormalized(),
                                        qualityFlags = snapshotFlags
                                    )
                                }
                            }
                            tmpFile.delete()
                            showShutterFlash = true
                            runCatching { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
                            captureInFlight.set(false)
                            controller.onCaptureCompleted(snapshotHash, System.currentTimeMillis())
                            SafeLogger.info("CameraScanner", if (isAuto) "auto_captured" else "manual_captured")
                            if (replacePageId != null) {
                                delay(160)
                                onPageReplaced?.invoke()
                            }
                        } catch (e: Exception) {
                            tmpFile.delete()
                            captureInFlight.set(false)
                            controller.onCaptureFailed(System.currentTimeMillis())
                            SafeLogger.error("CameraScanner", "capture_save_failed", ErrorCode.FILE_WRITE_FAILED, e)
                            snackbarHost.showSnackbar("Failed to save captured page.")
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    tmpFile.delete()
                    captureInFlight.set(false)
                    controller.onCaptureFailed(System.currentTimeMillis())
                    SafeLogger.error("CameraScanner", "image_capture_error", ErrorCode.UNKNOWN, exception)
                    scope.launch { snackbarHost.showSnackbar("Capture failed — please try again.") }
                }
            }
        )
    }

    // Bind CameraX whenever permission is granted and PreviewView is ready
    DisposableEffect(hasCameraPermission, previewViewRef) {
        val pv = previewViewRef
        if (!hasCameraPermission || pv == null) {
            return@DisposableEffect onDispose {}
        }

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val extractor = CameraFrameExtractor(maxLongSide = 180)
        val detector = YPlanePageDetector()
        var providerRef: ProcessCameraProvider? = null

        val listener = Runnable {
            try {
                val cameraProvider = cameraProviderFuture.get()
                providerRef = cameraProvider

                // Align Preview, ImageCapture, and ImageAnalysis to the exact same 4:3 FOV
                val shared43Selector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()

                val preview = Preview.Builder()
                    .setResolutionSelector(shared43Selector)
                    .build()
                    .also {
                        it.surfaceProvider = pv.surfaceProvider
                    }

                val imageCapture = ImageCapture.Builder()
                    .setResolutionSelector(shared43Selector)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()

                val analysisResolutionSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(analysisResolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                    try {
                        val yFrame = extractor.extractUprightYFrame(imageProxy)
                        val det = detector.detect(
                            frame = yFrame,
                            mode = scanModeRef.get(),
                            previousQuad = controller.currentQuad()
                        )
                        val now = System.currentTimeMillis()
                        val snap = controller.onFrameAnalyzed(det, now)
                        val fw = yFrame.width
                        val fh = yFrame.height
                        mainExecutor.execute {
                            analysisFrameWidth = fw
                            analysisFrameHeight = fh
                            analysisMs = det.analysisTimeMs
                            lastAnalyzedHash = det.dHash
                            uiSnapshot = snap
                            if (snap.shouldTriggerAutoCapture) {
                                triggerFullResCapture(isAuto = true, triggeredHash = det.dHash)
                            }
                        }
                    } finally {
                        imageProxy.close()
                    }
                }

                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                    imageAnalysis
                )

                boundCamera = camera
                imageCaptureUseCase = imageCapture
                hasFlashUnit = camera.cameraInfo.hasFlashUnit()
                cameraErrorText = null
            } catch (e: Exception) {
                SafeLogger.error("CameraScanner", "camera_bind_failed", ErrorCode.UNKNOWN, e)
                cameraErrorText = "Camera unavailable on this device."
                uiSnapshot = controller.onCameraError()
            }
        }

        cameraProviderFuture.addListener(listener, mainExecutor)

        onDispose {
            runCatching { providerRef?.unbindAll() }
            boundCamera = null
            imageCaptureUseCase = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (!hasCameraPermission) {
            CameraPermissionFallback(
                deniedOnce = permissionDeniedOnce,
                onBack = onBack,
                onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                onOpenSettings = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    context.startActivity(intent)
                },
                onImportImages = { importLauncher.launch("image/*") }
            )
        } else if (cameraErrorText != null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = cameraErrorText ?: "Camera error",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { importLauncher.launch("image/*") }) {
                        Text("Import Photo")
                    }
                    OutlinedButton(onClick = onBack) {
                        Text("Back")
                    }
                }
            }
        } else {
            // Live CameraX Preview (FIT_CENTER guarantees the full 4:3 sensor FOV matches ImageAnalysis 1:1)
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FIT_CENTER
                        implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                        previewViewRef = this
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(boundCamera, previewViewRef) {
                        detectTapGestures { offset ->
                            val pv = previewViewRef ?: return@detectTapGestures
                            val cam = boundCamera ?: return@detectTapGestures
                            focusRingOffset = offset
                            val pt = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                            val action = FocusMeteringAction.Builder(pt)
                                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                .build()
                            cam.cameraControl.startFocusAndMetering(action)
                        }
                    }
            )

            // Real-Time Detected Page Quadrilateral + Gutter Overlay mapped to exact FIT_CENTER preview rect
            PageOutlineOverlay(
                quad = uiSnapshot.smoothedQuad,
                state = uiSnapshot.state,
                frameWidth = analysisFrameWidth,
                frameHeight = analysisFrameHeight,
                showGutter = scanMode == ScanMode.DOUBLE_PAGE_BOOK && uiSnapshot.gutter?.isSafeToSplit == true,
                gutterFraction = uiSnapshot.gutter?.xFraction ?: 0.5f,
                modifier = Modifier.fillMaxSize()
            )

            // Subtle ID Card framing guide when in ID_CARD mode
            if (scanMode == ScanMode.ID_CARD && replacePageId == null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cardW = size.width * 0.80f
                    val cardH = cardW / 1.586f
                    val left = (size.width - cardW) / 2f
                    val top = (size.height - cardH) / 2f - 24.dp.toPx()
                    drawRoundRect(
                        color = Color(0xFF2DD4BF).copy(alpha = 0.85f),
                        topLeft = Offset(left, top),
                        size = ComposeSize(cardW, cardH),
                        cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                        style = Stroke(
                            width = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f), 0f)
                        )
                    )
                }
            }

            // Animated Tap-to-Focus emerald reticle
            focusRingOffset?.let { tapPos ->
                val ringScale by animateFloatAsState(
                    targetValue = 1f,
                    label = "focusRingScale"
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val radius = 34.dp.toPx() * ringScale
                    drawCircle(
                        color = Color(0xFF2DD4BF),
                        radius = radius,
                        center = tapPos,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = Color(0xFF2DD4BF).copy(alpha = 0.14f),
                        radius = radius,
                        center = tapPos
                    )
                }
            }

            // Brief white shutter flash
            if (showShutterFlash) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.55f))
                )
            }

            // Top HUD Bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = {
                            if (replacePageId == null && pages.isEmpty()) {
                                scope.launch {
                                    runCatching { repository.deleteDocument(documentId) }
                                    onBack()
                                }
                            } else {
                                onBack()
                            }
                        },
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.5f))
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }

                    // Mode Toggle Pill (Single vs 2-Page Book)
                    Surface(
                        color = Color.Black.copy(alpha = 0.58f),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Row(modifier = Modifier.padding(3.dp)) {
                            ModeChip(
                                label = "1-Page",
                                selected = scanMode == ScanMode.SINGLE_PAGE,
                                onClick = { scanMode = ScanMode.SINGLE_PAGE; idCardFrontFile?.delete(); idCardFrontFile = null }
                            )
                            ModeChip(
                                label = "Book",
                                selected = scanMode == ScanMode.DOUBLE_PAGE_BOOK,
                                onClick = { scanMode = ScanMode.DOUBLE_PAGE_BOOK; idCardFrontFile?.delete(); idCardFrontFile = null }
                            )
                            ModeChip(
                                label = "ID Card",
                                selected = scanMode == ScanMode.ID_CARD,
                                onClick = { scanMode = ScanMode.ID_CARD }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (hasFlashUnit) {
                            IconButton(
                                onClick = {
                                    torchEnabled = !torchEnabled
                                    boundCamera?.cameraControl?.enableTorch(torchEnabled)
                                },
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.5f))
                            ) {
                                Icon(
                                    imageVector = if (torchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                                    contentDescription = "Toggle flash",
                                    tint = if (torchEnabled) Color(0xFFFBBF24) else Color.White
                                )
                            }
                        }

                        IconButton(
                            onClick = { importLauncher.launch("image/*") },
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.5f))
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = "Import image", tint = Color.White)
                        }
                    }
                }

                // Guidance Status Pill
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val dotColor = when (uiSnapshot.state) {
                            CaptureState.STABILIZING, CaptureState.READY, CaptureState.CAPTURED -> Color(0xFF10B981)
                            CaptureState.LOW_LIGHT, CaptureState.TOO_BLURRY, CaptureState.PAGE_CLIPPED -> Color(0xFFF59E0B)
                            CaptureState.WAITING_FOR_NEXT_PAGE -> Color(0xFF38BDF8)
                            else -> Color(0xFF94A3B8)
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Text(
                            text = when {
                                isSessionPaused -> "Paused — tap Resume when ready"
                                scanMode == ScanMode.ID_CARD && replacePageId == null -> {
                                    if (idCardFrontFile == null) "ID Card (1/2): Point at FRONT side (1s)" else "ID Card (2/2): Flip & point at BACK side (1s)"
                                }
                                else -> uiSnapshot.guidance
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }
            }

            // Bottom Capture Controls
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Auto/Manual + Pause/Resume Pill Controls
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            color = if (autoCapture && !isSessionPaused) Color(0xFF10B981).copy(alpha = 0.22f) else Color.White.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.clickable {
                                isSessionPaused = false
                                autoCapture = !autoCapture
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = if (autoCapture && !isSessionPaused) Color(0xFF34D399) else Color.LightGray,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (autoCapture) "Auto" else "Manual",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White
                                )
                            }
                        }

                        if (autoCapture && replacePageId == null) {
                            Surface(
                                color = if (isSessionPaused) Color(0xFFF59E0B).copy(alpha = 0.28f) else Color.White.copy(alpha = 0.12f),
                                shape = CircleShape,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .clickable { isSessionPaused = !isSessionPaused }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isSessionPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                        contentDescription = if (isSessionPaused) "Resume auto-capture" else "Pause auto-capture",
                                        tint = if (isSessionPaused) Color(0xFFFBBF24) else Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Shutter Button with Animated Stability Ring
                    val animatedProgress by animateFloatAsState(
                        targetValue = uiSnapshot.stabilityProgress,
                        label = "stabilityRing"
                    )
                    Box(
                        modifier = Modifier
                            .size(74.dp)
                            .clip(CircleShape)
                            .clickable { triggerFullResCapture(isAuto = false) },
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.28f),
                                style = Stroke(width = 4.dp.toPx())
                            )
                            if (animatedProgress > 0.01f) {
                                drawArc(
                                    color = Color(0xFF10B981),
                                    startAngle = -90f,
                                    sweepAngle = 360f * animatedProgress,
                                    useCenter = false,
                                    style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round)
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .border(2.dp, Color.Black.copy(alpha = 0.15f), CircleShape)
                        )
                    }

                    // Finish & Page Count Button (or Cancel when retaking a single page)
                    if (replacePageId != null) {
                        OutlinedButton(
                            onClick = onBack,
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Text("Cancel", color = Color.White)
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = if (pages.isNotEmpty()) Color(0xFF10B981) else Color.White.copy(alpha = 0.14f),
                            border = BorderStroke(
                                1.dp,
                                if (pages.isNotEmpty()) Color(0xFF6EE7B7) else Color.White.copy(alpha = 0.18f)
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .clickable(enabled = pages.isNotEmpty()) {
                                    onFinishToReview(documentId)
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    start = if (lastThumbBitmap != null) 6.dp else 14.dp,
                                    end = 14.dp,
                                    top = 6.dp,
                                    bottom = 6.dp
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (lastThumbBitmap != null) {
                                    Image(
                                        bitmap = lastThumbBitmap!!,
                                        contentDescription = "Last captured page",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(width = 28.dp, height = 36.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .border(1.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(7.dp))
                                    )
                                } else {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = null,
                                        tint = if (pages.isNotEmpty()) Color(0xFF042016) else Color.White.copy(alpha = 0.55f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Text(
                                    text = if (pages.isEmpty()) "Done" else "Done (${pages.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = if (pages.isNotEmpty()) Color(0xFF042016) else Color.White.copy(alpha = 0.6f)
                                )
                            }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHost,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 110.dp)
        )
    }
}

@Composable
private fun ModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) Color(0xFF10B981) else Color.Transparent,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color(0xFF042016) else Color.White,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun PageOutlineOverlay(
    quad: PageQuad?,
    state: CaptureState,
    frameWidth: Int,
    frameHeight: Int,
    showGutter: Boolean,
    gutterFraction: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (quad == null) return@Canvas
        val viewW = size.width
        val viewH = size.height
        if (viewW <= 0f || viewH <= 0f) return@Canvas

        // Match PreviewView.ScaleType.FIT_CENTER exactly
        val frameAspect = frameWidth.coerceAtLeast(1).toFloat() / frameHeight.coerceAtLeast(1).toFloat()
        val viewAspect = viewW / viewH
        val drawW: Float
        val drawH: Float
        if (viewAspect > frameAspect) {
            drawH = viewH
            drawW = drawH * frameAspect
        } else {
            drawW = viewW
            drawH = drawW / frameAspect
        }
        val offsetX = (viewW - drawW) * 0.5f
        val offsetY = (viewH - drawH) * 0.5f

        val tl = Offset(offsetX + quad.topLeft.x * drawW, offsetY + quad.topLeft.y * drawH)
        val tr = Offset(offsetX + quad.topRight.x * drawW, offsetY + quad.topRight.y * drawH)
        val br = Offset(offsetX + quad.bottomRight.x * drawW, offsetY + quad.bottomRight.y * drawH)
        val bl = Offset(offsetX + quad.bottomLeft.x * drawW, offsetY + quad.bottomLeft.y * drawH)

        val strokeColor = when (state) {
            CaptureState.STABILIZING, CaptureState.READY -> Color(0xFF10B981)
            CaptureState.PAGE_CLIPPED, CaptureState.TOO_BLURRY, CaptureState.LOW_LIGHT -> Color(0xFFF59E0B)
            else -> Color(0xFF38BDF8)
        }

        val path = Path().apply {
            moveTo(tl.x, tl.y)
            lineTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(bl.x, bl.y)
            close()
        }

        drawPath(path, color = strokeColor.copy(alpha = 0.16f))
        drawPath(path, color = strokeColor, style = Stroke(width = 3.dp.toPx()))

        if (showGutter) {
            val topMid = Offset(
                tl.x + (tr.x - tl.x) * gutterFraction,
                tl.y + (tr.y - tl.y) * gutterFraction
            )
            val botMid = Offset(
                bl.x + (br.x - bl.x) * gutterFraction,
                bl.y + (br.y - bl.y) * gutterFraction
            )
            drawLine(
                color = Color.White.copy(alpha = 0.85f),
                start = topMid,
                end = botMid,
                strokeWidth = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 12f), 0f)
            )
        }

        listOf(tl, tr, br, bl).forEach { pt ->
            drawCircle(color = strokeColor, radius = 6.dp.toPx(), center = pt)
            drawCircle(color = Color.White, radius = 6.dp.toPx(), center = pt, style = Stroke(width = 2.dp.toPx()))
        }
    }
}

@Composable
private fun CameraPermissionFallback(
    deniedOnce: Boolean,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onImportImages: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.CameraAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("Camera Permission Needed", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Allow camera access to detect and scan book pages offline. You can also import photos without granting camera access.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onRequestPermission) { Text("Allow Camera") }
                    if (deniedOnce) {
                        OutlinedButton(onClick = onOpenSettings) { Text("App Settings") }
                    }
                }
                OutlinedButton(onClick = onImportImages, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Import Photos Instead")
                }
            }
        }
    }
}
