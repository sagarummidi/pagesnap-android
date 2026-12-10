# PageSnap

**100% Offline, Fast, Deterministic Android Book & Document Scanner**

PageSnap is a privacy-first Android scanner built with Kotlin, Jetpack Compose, CameraX, Room, and on-device ML Kit OCR. No cloud uploads, no accounts, no ads, no subscriptions, and zero telemetry—every scan, crop, shadow cleanup, OCR pass, compression, and export runs completely on your phone.

---

## Key Features (`v2.1.0`)

### Scanning & Capture
- **1-Second Direct Auto-Capture:** Point steadily at any page for 1 second to snap automatically—no nagging framing popups.
- **Anti-Double-Capture Lock:** Area-averaged `8×9` perceptual hashing (`dHash`) + synchronous capture lock prevents duplicate captures of the same page.
- **Continuous Book Scanning + Pause / Resume:** Scan entire books hands-free with a 1-tap Pause/Resume toggle in the camera HUD.
- **3 Dedicated Modes:** **1-Page Document**, **2-Page Book Spread** (with automatic left/right split), and **2-in-1 A4 ID Card** (guided front + back capture composed onto one A4 sheet).
- **Flagship Camera HUD:** Animated tap-to-focus emerald reticle, flash toggle, Auto/Manual shutter, stability ring, and a live miniature thumbnail of your last captured page.
- **Offline PDF & Image Import + "Share to PageSnap":** Import multi-page PDFs or gallery photos, append pages to existing documents, or share PDFs/images directly from WhatsApp, Files, Gallery, or Gmail.

### Image Processing & Book Integrity
- **Book Clean Filter:** Conventional 2D integral-image illumination flattening + subtle text-clarity unsharp masking to remove dark book-spine/hand shadows and uneven desk lighting—zero AI hallucination.
- **5 Enhancement Profiles + "Apply to All":** `Original Color`, `Book Clean`, `Grayscale`, `Black & White`, and `Notes`—with a 1-tap prompt to apply to **This Page** or **All Pages**.
- **Precision Manual & Auto Crop:** 4-corner draggable overlay with live magnification loupe, `Auto` edge re-detection, lossless `90°` rotation, and before/after comparison.
- **Book Integrity & Chapter Check:** Instant **Book Quality Score (`0–100`)** that reads printed page numbers to flag **missing page gaps**, **out-of-order pages**, **duplicate content** (`≥ 72%` OCR token overlap), **blank pages**, and blurry/low-light pages—plus **automatic chapter navigation**.

### Reading, Organization & Search
- **Editorial Studio UI:** Custom adaptive icon + **Warm Paper Light** and **Obsidian Studio Dark** themes (switchable in Settings).
- **Live Page-1 Cover Thumbnails & Smart Categories:** Filter your library by **All**, **Books**, **IDs**, **Notes**, or **Docs**.
- **Pinch & Double-Tap Zoom + Swipe Navigation:** Double-tap (`2.4×`) or pinch (`1×–4×`) to inspect fine print, swipe left/right between pages with haptic feedback, or replace any page in-place via camera/gallery.
- **Bookmarks, Page Notes & Offline Search:** Bookmark key pages, attach study notes, search globally across titles + OCR text, or **search within a single book**.
- **Offline Document Merge:** Combine 2+ documents in chosen order into one.

### Export, Compression & Privacy
- **7 Offline Export Formats:** **Searchable PDF** (invisible OCR layer), **Image PDF**, **Editable DOCX** (reconstructed headings, paragraphs & lists), **Layout DOCX**, **Markdown (`.md`)**, **Plain Text (`.txt`)**, and **JPG Zip**.
- **Exact Target-KB Compression:** Binary-search optimizer fits exports strictly under `≤ 100 KB`, `≤ 200 KB`, `≤ 300 KB`, `≤ 500 KB`, or `≤ 1 MB` (ideal for exam & government portals), plus 4 presets and a manual quality slider.
- **1-Tap Privacy Watermark & 128-Bit PDF Password Protection:** Stamp tiled KYC/Bank/Confidential watermarks and encrypt exported PDFs offline (standard PDF 1.4 RC4-128).
- **1-Tap Quick Share PDF & Local Library Backup:** Quick-share balanced PDFs straight from Home or Review, monitor storage health, and export a full offline `.zip` backup of your library.

---

## Architecture & Tech Stack

- **Language & UI:** Kotlin, Jetpack Compose, Material 3
- **Camera & Vision:** CameraX (`Preview`, `ImageAnalysis`, `ImageCapture`), custom Y-plane detector, Cue C RGB edge refiner, homography perspective warper, integral-image enhancers
- **OCR:** On-device Google ML Kit Text Recognition (`com.google.mlkit:text-recognition`)
- **Persistence:** Room SQLite (`v2`), immutable scoped file storage, SharedPreferences metadata store
- **Verification:** `44/44` automated JUnit + Robolectric tests across `15` suites

See [`ARCHITECTURE.md`](ARCHITECTURE.md) for the complete system diagram and module map.

---

## Building from Source

### Prerequisites
- Android Studio (Ladybug or newer) or JDK 17 + Android SDK (`compileSdk = 35`, `minSdk = 26`)

### Build & Test Commands
```bash
# Run all 44 unit tests
./gradlew testDebugUnitTest

# Build debug APK (arm64-v8a)
./gradlew assembleDebug
```

The APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.

---

## Privacy Guarantee

PageSnap requests only the `CAMERA` permission (at runtime, when you tap Scan). It does not include any analytics SDKs, ad networks, or cloud sync services. Every original scan stays on your device and is never overwritten.

## License

Released under the [MIT License](LICENSE).
