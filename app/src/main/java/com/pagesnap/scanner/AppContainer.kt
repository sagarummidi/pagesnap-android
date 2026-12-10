package com.pagesnap.scanner

import android.content.Context
import com.pagesnap.scanner.core.common.DefaultDispatcherProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.data.db.ScannerDatabase
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.data.repository.RoomDocumentRepository
import com.pagesnap.scanner.core.storage.FileSystemPageStorage
import com.pagesnap.scanner.core.storage.PageFileStorage
import com.pagesnap.scanner.core.ocr.MlKitOcrEngine
import com.pagesnap.scanner.core.ocr.OcrEngine
import com.pagesnap.scanner.core.export.DocumentExportManager
import com.pagesnap.scanner.core.ocr.OcrPipeline
import com.pagesnap.scanner.core.vision.PageProcessingPipeline

class AppContainer(context: Context) {
    val dispatchers: DispatcherProvider = DefaultDispatcherProvider()
    val database: ScannerDatabase = ScannerDatabase.build(context)
    val storage: PageFileStorage = FileSystemPageStorage(
        rootDir = context.filesDir,
        dispatchers = dispatchers
    )
    val documentRepository: DocumentRepository = RoomDocumentRepository(
        documentDao = database.documentDao(),
        pageDao = database.pageDao(),
        ocrBlockDao = database.ocrBlockDao(),
        exportDao = database.exportDao(),
        storage = storage,
        dispatchers = dispatchers
    )
    val pageProcessingPipeline: PageProcessingPipeline = PageProcessingPipeline(
        repository = documentRepository,
        storage = storage,
        dispatchers = dispatchers
    )
    val ocrEngine: OcrEngine = MlKitOcrEngine(dispatchers = dispatchers)
    val ocrPipeline: OcrPipeline = OcrPipeline(
        engine = ocrEngine,
        repository = documentRepository,
        dispatchers = dispatchers
    )
    val exportManager: DocumentExportManager = DocumentExportManager(
        rootDir = context.filesDir,
        repository = documentRepository,
        storage = storage,
        dispatchers = dispatchers
    )
}
