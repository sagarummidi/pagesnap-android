package com.pagesnap.scanner

import android.content.Context
import com.pagesnap.scanner.core.common.DefaultDispatcherProvider
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.data.db.ScannerDatabase
import com.pagesnap.scanner.core.data.repository.DocumentRepository
import com.pagesnap.scanner.core.data.repository.RoomDocumentRepository
import com.pagesnap.scanner.core.storage.FileSystemPageStorage
import com.pagesnap.scanner.core.storage.PageFileStorage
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
        exportDao = database.exportDao(),
        storage = storage,
        dispatchers = dispatchers
    )
    val pageProcessingPipeline: PageProcessingPipeline = PageProcessingPipeline(
        repository = documentRepository,
        storage = storage,
        dispatchers = dispatchers
    )
}
