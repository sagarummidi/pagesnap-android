# PageSnap (`com.pagesnap.scanner`) — Architecture & Complete Feature Reference

**Version:** `v1.7.0` (`versionCode = 10`)  
**Platform:** Android (Kotlin, Jetpack Compose, Material 3, CameraX, Room, ML Kit On-Device OCR)  
**SDK Targets:** `minSdk = 26` · `compileSdk = 35` · `targetSdk = 35` · ABI: `arm64-v8a`  
**Core Guarantee:** 100% offline, on-device processing · Zero accounts, zero ads, zero telemetry, zero cloud uploads · Non-destructive immutable originals.

---

## 1. High-Level System Architecture

```mermaid
flowchart TD
    UI["Jetpack Compose UI (Editorial Studio Theme)\nHome · CameraScanner · Review · PageEditor · Export · Settings"]
    NAV["PageSnapNavHost (NavGraph.kt)\nRoutes + Share-to-PageSnap Intent Handler"]
    DI["AppContainer (Manual DI Singleton)"]

    CAM["Camera & Capture Layer\nCameraX Preview + ImageAnalysis\nCameraFrameExtractor · CaptureController"]
    VIS["Computer Vision & Enhancement\nYPlanePageDetector · PageEdgeRefiner · PerspectiveWarper\nImageEnhancer · IdCardComposer · PageQualityAnalyzer\nPerceptualHash · PageProcessingPipeline"]
    OCR["On-Device OCR Layer\nMlKitOcrEngine · OcrPipeline\nBlockStructureClassifier"]
    EXP["Export, Compression & Validation\nDocumentExportManager · PdfExporter · DocxExporter\nTextExporter · WatermarkRenderer · ExportValidator"]
    DATA["Persistence & Storage Layer\nDocumentRepository · ScannerDatabase (Room v2)\nPageFileStorage · DocumentImportHelper · ExifBitmapDecoder"]

    UI --> NAV --> DI
    DI --> CAM
    DI --> VIS
    DI --> OCR
    DI --> EXP
    DI --> DATA
    CAM --> VIS
    VIS --> DATA
    OCR --> DATA
    EXP --> DATA
```

---

## 2. Module & Package Breakdown

### App Entry & Navigation
- `PageSnapApp.kt` — Application class initializing the single `AppContainer`.
- `AppContainer.kt` — Zero-overhead manual dependency injection container wiring Room DB, `PageFileStorage`, `DocumentRepository`, `PageProcessingPipeline`, `OcrPipeline`, and `DocumentExportManager`.
- `MainActivity.kt` — Edge-to-edge Compose host, persistent `AppThemeMode` (`SYSTEM`, `LIGHT`, `DARK`) state, and `ACTION_SEND` / `ACTION_SEND_MULTIPLE` share-intent receiver (`"Share to PageSnap"`).
- `ui/navigation/NavGraph.kt` — Single-activity navigation graph covering `HOME`, `SCAN`, `REPLACE_SCAN`, `REVIEW`, `EDITOR`, `EXPORT`, and `SETTINGS`, plus automatic ingestion of incoming shared PDFs/images.
- `ui/theme/Theme.kt` — **Editorial Studio** design system: **Warm Paper Light** (`#F6F4EE` alabaster canvas, `#FFFFFF` cards, `#0D7A5F` deep emerald) and **Obsidian Studio Dark** (`#0B1014` midnight canvas, `#121920` charcoal cards, `#10B981` luminous jade), backed by `ThemePreferenceStore`.

### Core Camera & Real-Time Capture (`core/camera/`)
- `CameraFrameExtractor.kt` — Zero-allocation Y-plane luminance extraction and upright orientation mapping from CameraX `ImageProxy`.
- `CaptureController.kt` — Deterministic state machine powering **direct 1-second hold-to-capture** with zero nagging distance/blur blockers, plus synchronous thread-safe anti-double-capture gating using 8×9 area-averaged perceptual hashing (`PerceptualHash`) and cooldown guards.

### Computer Vision & Image Processing (`core/vision/`)
- `YPlanePageDetector.kt` — Real-time document quadrilateral and 2-page book gutter detection on live camera luminance frames.
- `PageEdgeRefiner.kt` — High-accuracy full-resolution paper boundary refinement (Cue C center-seeded RGB paper segmentation + edge snapping) for clean document cropping.
- `PerspectiveWarper.kt` — Sub-pixel projective homography warp mapping any 4-corner normalized quadrilateral (`PageQuad`) to a flat rectangular page.
- `ImageEnhancer.kt` — On-device enhancement filters (`ORIGINAL_COLOR`, `BOOK_PAGE_CLEAN`, `CRISP_BW`, `GRAYSCALE_PRINT`, `WHITEBOARD_BOOST`) with illumination/shadow normalization.
- `IdCardComposer.kt` — Composes front + back ID card captures onto a single crisp, centered A4 portrait sheet (with clean margins and subtle framing).
- `PageQualityAnalyzer.kt` — Lightweight blur/glare/low-light diagnostic flagging for optional user review.
- `PerceptualHash.kt` — Area-averaged 8×9 dHash (64-bit) with Hamming distance threshold to prevent duplicate captures of the same page.
- `PageProcessingPipeline.kt` — Orchestrates crop, lossless rotation (`0°/90°/180°/270°`), enhancement, 2-page book spread splitting (`LTR`/`RTL`), thumbnail generation, and batch **"Apply to All Pages"** updates without ever mutating original captures.

### On-Device OCR (`core/ocr/`)
- `OcrEngine.kt` / `MlKitOcrEngine.kt` — Fully offline Google ML Kit Text Recognition wrapper returning line-level bounding boxes and text blocks.
- `OcrPipeline.kt` — Per-page and full-document OCR runner + `BlockStructureClassifier` (classifies headings, paragraphs, and list items for clean DOCX/Markdown export and invisible multi-line PDF text layers).

### Export, Compression & Privacy (`core/export/`)
- `DocumentExportManager.kt` — Unified export coordinator supporting:
  - **Compression Presets:** `HIGH_QUALITY`, `BALANCED`, `COMPACT`, `SMALLEST` (custom JPEG quality + max pixel dimension).
  - **Exact Target-KB Binary Search:** Automatically solves for the sharpest quality/resolution that fits strictly under `≤ 100 KB`, `≤ 200 KB`, `≤ 300 KB`, `≤ 500 KB`, or `≤ 1 MB` (ideal for exam & government portals).
  - **Page Range Filtering** (e.g., `1-5, 8`) and optional bottom page numbers.
- `PdfExporter.kt` — Streaming multi-page PDF generator supporting both **Image PDF** and **Searchable PDF** (with invisible aligned multi-line OCR text layer) across `A4`, `Letter`, and `Fit to Page`.
- `DocxExporter.kt` — Native OpenXML `.docx` generator embedding crisp pages / layout structure cleanly readable by Microsoft Word and Google Docs.
- `TextExporter.kt` — Structured `.md` (Markdown) and `.txt` (Plain Text) exporters powered by OCR blocks, plus compressed `JPG Zip` archive export.
- `WatermarkRenderer.kt` — 1-tap diagonal tiled **Privacy Watermark** overlay (e.g., `FOR KYC ONLY · 10 DEC 2026`, `FOR BANK USE ONLY`, `SELF ATTESTED`, `CONFIDENTIAL`, or custom text).
- `ExportValidator.kt` — Post-export structural & size verification before presenting Share / Save As actions.

### Data Persistence & Storage (`core/data/`, `core/storage/`, `core/common/`)
- `ScannerDatabase.kt`, `Entities.kt`, `Daos.kt` — Room database (`version = 2` with lossless `v1 → v2` migration) storing `DocumentEntity`, `PageEntity` (including persistent `rotationDegrees`, normalized `cornersNormalized`, `enhancementProfile`, `isSpread`), `OcrBlockEntity`, and `ExportRecordEntity`.
- `DocumentRepository.kt` — Reactive Flow-based repository supporting document CRUD, OCR full-text search, page reordering, **in-place page replacement** (`replaceOriginalPage`), and **offline multi-document merging** (`mergeDocuments`).
- `PageFileStorage.kt` — Scoped internal storage manager isolating immutable `originals/`, `processed/`, `thumbs/`, and `exports/` with one-tap cache cleanup in Settings.
- `DocumentImportHelper.kt` — Offline multi-page PDF importer (via Android `PdfRenderer`) and multi-image gallery importer.
- `ExifBitmapDecoder.kt` — Memory-safe bounded bitmap decoder with exact lossless EXIF + user rotation handling.

---

## 3. Complete Feature List (PageSnap v1.7.0)

### Scanning & Capture
1. **1-Second Direct Auto-Capture:** Point steadily at any page for 1 second to snap automatically—zero nagging distance/clipping popups.
2. **Smart Anti-Double-Capture Lock:** 8×9 perceptual hashing + atomic capture lock prevents accidentally capturing the same page twice.
3. **3 Dedicated Capture Modes:**
   - **Single Page (`1-Page`):** Fast single-sheet scanning.
   - **2-Page Book Spread (`Book`):** Captures open book spreads and splits left/right pages cleanly.
   - **2-in-1 ID Card (`ID Card`):** Guided front + back capture with dashed card-aspect framing, auto-composed onto a single A4 sheet.
4. **Flagship Camera HUD:** Animated tap-to-focus emerald reticle, flash/torch toggle, Auto/Manual shutter toggle, live stability ring around the shutter, and a **live miniature thumbnail** of the last captured page inside the `Done (N)` pill.
5. **Offline PDF & Image Import:** Import multi-page PDFs or gallery photos from Home, append PDFs/images directly inside any existing document in Review, or use **"Share to PageSnap"** from WhatsApp, Files, Gallery, or Gmail.

### Reviewing, Editing & Organizing
6. **Live Page-1 Cover Thumbnails:** Every document card in the Home library displays a miniature cover preview of Page 1, page count pill, and timestamp.
7. **Left/Right Swipe Page Navigation:** Inside the Page Editor, swipe left/right (with subtle haptic ticks) or use `< Page X of N >` controls without going back to the grid.
8. **Double-Tap (`2.4×`) & Pinch-to-Zoom (`1×–4×`):** Zoom and pan on any scanned page to inspect small text or signatures, with a 1-tap reset pill.
9. **Precision Manual & Auto Cropping:** 4-corner draggable crop overlay with live magnification loupe, `Auto` edge re-detection, and `Full` frame reset.
10. **Enhancement Filters + "Apply to All":** 5 filters (`Original`, `Book Clean`, `Crisp B&W`, `Grayscale`, `Whiteboard`)—when editing multi-page docs, prompts whether to apply to **This Page** or **All Pages**.
11. **In-Place Retake or Gallery Replace:** Replace any bad page in its exact page position via camera retake or gallery photo without disturbing page order.
12. **Lossless 90° Rotation & Spread Split:** Persistent rotation across exports and 1-tap 2-page spread splitting.
13. **Before/After Compare & Page Reordering:** Toggle original vs. processed view, reorder pages left/right, rename documents, and delete with confirmation.
14. **Offline Document Merge:** Select 2+ documents in the Home library to combine them in chosen order into a single document.

### On-Device OCR & Search
15. **Offline ML Kit Text Recognition:** Run OCR per page or across an entire document with zero internet.
16. **Instant Full-Text Search:** Home search bar matches both document titles and recognized OCR text across your entire library.
17. **1-Tap Copy Text:** Copy recognized text from a single page or an entire document to the clipboard.

### Export, Compression & Privacy
18. **6 Offline Export Formats:** Searchable PDF (invisible OCR layer), Image PDF, DOCX (Word), Markdown (`.md`), Plain Text (`.txt`), and JPG Zip.
19. **Exact Target-KB Compression:** 1-tap size limits (`≤ 100 KB`, `≤ 200 KB`, `≤ 300 KB`, `≤ 500 KB`, `≤ 1 MB`) using binary search for maximum sharpness under portal caps, plus 4 manual presets + quality slider.
20. **1-Tap Privacy Watermark:** Stamp tiled purpose + date watermarks (`FOR KYC ONLY`, `FOR BANK USE ONLY`, `SELF ATTESTED`, `CONFIDENTIAL`, or custom text) onto exported documents.
21. **1-Tap Quick Share PDF:** Share a balanced PDF directly from the Home library (`⋮` menu) or the Review screen top bar without opening Export.
22. **Advanced Export Controls:** Custom page ranges (`1-5, 8`), paper sizes (`A4`, `Letter`, `Fit`), optional bottom page numbers, post-export validation, Share sheet, and Storage Access Framework (`Save As`).

### Signature Design & Settings
23. **Editorial Studio Theme + Theme Switcher:** Switch anytime between **System**, **Paper Light**, and **Obsidian Dark** in Settings.
24. **Custom Adaptive App Icon:** Sculpted sapphire-to-emerald gradient with 3D-layered pages and a glowing cyan-emerald laser scan beam.
25. **Storage Management:** View offline storage footprint and clear temporary export/cache files safely in Settings.

---

## 4. Automated Test Coverage (`40/40` Passing Across 14 Suites)

| Test Suite | Coverage Area |
| :--- | :--- |
| `CaptureControllerTest` | 1-second auto-capture state machine & anti-double-capture lock |
| `PerceptualHashTest` | 8×9 area-averaged dHash stability & Hamming similarity |
| `YPlanePageDetectorTest` | Real-time luminance quad & book gutter detection |
| `PageEdgeRefinerTest` | Cue C center-seeded RGB paper segmentation & corner snapping |
| `PerspectiveWarperTest` | Homography warp accuracy & aspect ratio preservation |
| `ImageEnhancerTest` | Enhancement filter outputs & pixel integrity |
| `PageProcessingPipelineTest` | Crop, rotation, enhancement, spread split & batch apply-to-all |
| `BlockClassifierTest` | OCR heading/paragraph/list structural classification |
| `OcrPipelineTest` | On-device OCR persistence & search indexing |
| `ExportPipelineTest` | PDF, Searchable PDF, DOCX, TXT, MD, JPG Zip, Target-KB & Watermark |
| `FileSystemPageStorageTest` | Immutable original storage, paths & cleanup |
| `RoomDocumentRepositoryTest` | Room v2 persistence, reorder, replace-in-place & merge |
| `ScanSessionStateTest` | Session lifecycle & state transitions |
| `EndToEndFeatureAuditTest` | Full capture → process → OCR → export verification |
