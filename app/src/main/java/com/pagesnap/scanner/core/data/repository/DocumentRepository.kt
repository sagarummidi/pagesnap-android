package com.pagesnap.scanner.core.data.repository

import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.common.ProcessingStageMachine
import com.pagesnap.scanner.core.common.SafeLogger
import com.pagesnap.scanner.core.data.db.DocumentDao
import com.pagesnap.scanner.core.data.db.ExportDao
import com.pagesnap.scanner.core.data.db.OcrBlockDao
import com.pagesnap.scanner.core.data.db.PageDao
import com.pagesnap.scanner.core.data.db.toDomain
import com.pagesnap.scanner.core.data.db.toEntity
import com.pagesnap.scanner.core.data.model.Document
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ExportRecord
import com.pagesnap.scanner.core.data.model.ExportStatus
import com.pagesnap.scanner.core.data.model.OcrBlock
import com.pagesnap.scanner.core.data.model.Page
import com.pagesnap.scanner.core.data.model.QualityFlag
import com.pagesnap.scanner.core.data.model.ReadingDirection
import com.pagesnap.scanner.core.storage.PageFileStorage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.UUID

interface DocumentRepository {
    fun observeDocuments(): Flow<List<Document>>
    fun observeDocument(documentId: String): Flow<Document?>
    fun observePages(documentId: String): Flow<List<Page>>
    fun observePage(pageId: String): Flow<Page?>
    suspend fun getPages(documentId: String): List<Page>
    suspend fun getPage(pageId: String): Page?
    suspend fun updatePage(page: Page)
    suspend fun reorderPages(documentId: String, orderedPageIds: List<String>)
    fun observeOcrBlocks(pageId: String): Flow<List<OcrBlock>>
    suspend fun getOcrBlocksForDocument(documentId: String): List<OcrBlock>
    suspend fun replaceOcrBlocks(pageId: String, blocks: List<OcrBlock>)
    suspend fun searchDocumentIdsByOcrText(query: String): List<String>
    fun observeExports(documentId: String): Flow<List<ExportRecord>>

    suspend fun createDraftDocument(
        title: String,
        readingDirection: ReadingDirection = ReadingDirection.LTR
    ): Document

    suspend fun getDocument(documentId: String): Document?
    suspend fun renameDocument(documentId: String, newTitle: String)
    suspend fun updateDocumentStatus(documentId: String, target: ProcessingStage)
    suspend fun deleteDocument(documentId: String)
    suspend fun mergeDocuments(documentIds: List<String>, mergedTitle: String): Document

    suspend fun importOriginalPage(
        documentId: String,
        inputStream: InputStream,
        isSpread: Boolean = false,
        cornersNormalized: String? = null,
        qualityFlags: Set<QualityFlag> = emptySet()
    ): Page

    suspend fun replaceOriginalPage(
        pageId: String,
        inputStream: InputStream,
        isSpread: Boolean? = null,
        cornersNormalized: String? = null,
        qualityFlags: Set<QualityFlag> = emptySet()
    ): Page

    suspend fun deletePage(documentId: String, pageId: String)

    suspend fun recordExportStub(
        documentId: String,
        format: ExportFormat,
        mode: String,
        filePath: String,
        status: ExportStatus
    ): ExportRecord
}

class RoomDocumentRepository(
    private val documentDao: DocumentDao,
    private val pageDao: PageDao,
    private val ocrBlockDao: OcrBlockDao,
    private val exportDao: ExportDao,
    private val storage: PageFileStorage,
    private val dispatchers: DispatcherProvider,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : DocumentRepository {

    override fun observeDocuments(): Flow<List<Document>> =
        documentDao.observeActiveDocuments().map { list -> list.map { it.toDomain() } }

    override fun observeDocument(documentId: String): Flow<Document?> =
        documentDao.observeById(documentId).map { it?.toDomain() }

    override fun observePages(documentId: String): Flow<List<Page>> =
        pageDao.observePages(documentId).map { list -> list.map { it.toDomain() } }

    override fun observePage(pageId: String): Flow<Page?> =
        pageDao.observeById(pageId).map { it?.toDomain() }

    override suspend fun getPages(documentId: String): List<Page> = withContext(dispatchers.io) {
        pageDao.getPages(documentId).map { it.toDomain() }
    }

    override suspend fun getPage(pageId: String): Page? = withContext(dispatchers.io) {
        pageDao.getById(pageId)?.toDomain()
    }

    override suspend fun updatePage(page: Page) = withContext(dispatchers.io) {
        pageDao.update(page.toEntity())
    }

    override suspend fun reorderPages(documentId: String, orderedPageIds: List<String>) = withContext(dispatchers.io) {
        val existing = pageDao.getPages(documentId).associateBy { it.id }
        val reindexed = orderedPageIds.mapIndexedNotNull { idx, id ->
            existing[id]?.copy(pageIndex = idx)
        }
        if (reindexed.isNotEmpty()) {
            pageDao.updateAll(reindexed)
            documentDao.updatePageCount(documentId, reindexed.size, clockMs())
        }
    }

    override fun observeOcrBlocks(pageId: String): Flow<List<OcrBlock>> =
        ocrBlockDao.observeByPageId(pageId).map { list -> list.map { it.toDomain() } }

    override suspend fun getOcrBlocksForDocument(documentId: String): List<OcrBlock> = withContext(dispatchers.io) {
        ocrBlockDao.getByDocumentId(documentId).map { it.toDomain() }
    }

    override suspend fun replaceOcrBlocks(pageId: String, blocks: List<OcrBlock>) = withContext(dispatchers.io) {
        ocrBlockDao.deleteForPage(pageId)
        if (blocks.isNotEmpty()) {
            ocrBlockDao.upsertAll(blocks.map { it.toEntity() })
        }
    }

    override suspend fun searchDocumentIdsByOcrText(query: String): List<String> = withContext(dispatchers.io) {
        val q = query.trim()
        if (q.isEmpty()) emptyList() else ocrBlockDao.searchDocumentIdsByOcrText(q)
    }

    override fun observeExports(documentId: String): Flow<List<ExportRecord>> =
        exportDao.observeExports(documentId).map { list -> list.map { it.toDomain() } }

    override suspend fun createDraftDocument(
        title: String,
        readingDirection: ReadingDirection
    ): Document = withContext(dispatchers.io) {
        val now = clockMs()
        val safeTitle = title.trim().ifEmpty { "Untitled Scan" }
        val doc = Document(
            id = UUID.randomUUID().toString(),
            title = safeTitle,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            pageCount = 0,
            readingDirection = readingDirection,
            status = ProcessingStage.NEW
        )
        documentDao.upsert(doc.toEntity())
        SafeLogger.info("DocumentRepository", "draft_created", mapOf("readingDirection" to readingDirection.name))
        doc
    }

    override suspend fun getDocument(documentId: String): Document? = withContext(dispatchers.io) {
        documentDao.getById(documentId)?.toDomain()
    }

    override suspend fun renameDocument(documentId: String, newTitle: String) = withContext(dispatchers.io) {
        val cleaned = newTitle.trim()
        if (cleaned.isNotEmpty()) {
            documentDao.rename(documentId, cleaned, clockMs())
        }
    }

    override suspend fun updateDocumentStatus(documentId: String, target: ProcessingStage) =
        withContext(dispatchers.io) {
            val current = documentDao.getById(documentId)?.status ?: ProcessingStage.NEW
            val next = ProcessingStageMachine.transition(current, target)
            documentDao.updateStatus(documentId, next, clockMs())
        }

    override suspend fun mergeDocuments(documentIds: List<String>, mergedTitle: String): Document =
        withContext(dispatchers.io) {
            val created = createDraftDocument(mergedTitle)
            for (srcDocId in documentIds) {
                val srcPages = getPages(srcDocId)
                for (pg in srcPages) {
                    val srcFile = java.io.File(pg.processedPath ?: pg.originalPath)
                    if (srcFile.exists() && srcFile.length() > 0L) {
                        java.io.FileInputStream(srcFile).use { fis ->
                            val imported = importOriginalPage(
                                documentId = created.id,
                                inputStream = fis,
                                isSpread = pg.isSpread,
                                cornersNormalized = com.pagesnap.scanner.core.vision.PageQuad.fullFrame().serializeNormalized(),
                                qualityFlags = pg.qualityFlags
                            )
                            val synced = imported.copy(
                                enhancementProfile = pg.enhancementProfile,
                                processingStatus = ProcessingStage.READY_FOR_REVIEW
                            )
                            pageDao.update(synced.toEntity())
                        }
                    }
                }
            }
            getDocument(created.id) ?: created
        }

    override suspend fun deleteDocument(documentId: String) = withContext(dispatchers.io) {
        documentDao.deleteById(documentId)
        storage.deleteDocumentFiles(documentId)
        SafeLogger.info("DocumentRepository", "document_deleted")
    }

    override suspend fun importOriginalPage(
        documentId: String,
        inputStream: InputStream,
        isSpread: Boolean,
        cornersNormalized: String?,
        qualityFlags: Set<QualityFlag>
    ): Page = withContext(dispatchers.io) {
        val pageId = UUID.randomUUID().toString()
        val saved = storage.saveOriginal(documentId = documentId, pageId = pageId, inputStream = inputStream)
        val thumbPath = storage.generateThumbnail(
            documentId = documentId,
            pageId = pageId,
            sourcePath = saved.filePath
        )

        val currentCount = pageDao.countForDocument(documentId)
        val now = clockMs()
        val page = Page(
            id = pageId,
            documentId = documentId,
            pageIndex = currentCount,
            originalPath = saved.filePath,
            processedPath = null,
            thumbnailPath = thumbPath,
            width = saved.width,
            height = saved.height,
            captureTimestampEpochMs = now,
            processingStatus = ProcessingStage.CAPTURED,
            qualityFlags = qualityFlags,
            isSpread = isSpread,
            cornersNormalized = cornersNormalized
        )
        pageDao.upsert(page.toEntity())
        documentDao.updatePageCount(documentId, currentCount + 1, now)
        val docStatus = documentDao.getById(documentId)?.status ?: ProcessingStage.NEW
        if (ProcessingStageMachine.canTransition(docStatus, ProcessingStage.CAPTURED)) {
            documentDao.updateStatus(documentId, ProcessingStage.CAPTURED, now)
        }
        SafeLogger.info("DocumentRepository", "page_imported", mapOf("pageIndex" to page.pageIndex))
        page
    }

    override suspend fun replaceOriginalPage(
        pageId: String,
        inputStream: InputStream,
        isSpread: Boolean?,
        cornersNormalized: String?,
        qualityFlags: Set<QualityFlag>
    ): Page = withContext(dispatchers.io) {
        val existing = pageDao.getById(pageId)?.toDomain()
            ?: throw IllegalArgumentException("Page not found: $pageId")
        val now = clockMs()
        val versionKey = "${existing.id}_r$now"
        val saved = storage.saveOriginal(
            documentId = existing.documentId,
            pageId = versionKey,
            inputStream = inputStream
        )
        // Remove stale processed master so pipeline regenerates cleanly from new original
        existing.processedPath?.let { oldProc ->
            runCatching { java.io.File(oldProc).delete() }
        }
        val thumbPath = storage.generateThumbnail(
            documentId = existing.documentId,
            pageId = versionKey,
            sourcePath = saved.filePath
        )
        // Clear stale OCR blocks for the replaced page
        ocrBlockDao.deleteForPage(existing.id)

        val updated = existing.copy(
            originalPath = saved.filePath,
            processedPath = null,
            thumbnailPath = thumbPath,
            width = saved.width,
            height = saved.height,
            captureTimestampEpochMs = now,
            processingStatus = ProcessingStage.CAPTURED,
            qualityFlags = qualityFlags,
            isSpread = isSpread ?: existing.isSpread,
            cornersNormalized = cornersNormalized,
            rotationDegrees = 0
        )
        pageDao.update(updated.toEntity())
        documentDao.updatePageCount(existing.documentId, pageDao.countForDocument(existing.documentId), now)
        SafeLogger.info("DocumentRepository", "page_replaced_in_place", mapOf("pageIndex" to updated.pageIndex))
        updated
    }

    override suspend fun deletePage(documentId: String, pageId: String) = withContext(dispatchers.io) {
        pageDao.deleteById(pageId)
        val remaining = pageDao.getPages(documentId)
            .mapIndexed { idx, entity -> entity.copy(pageIndex = idx) }
        pageDao.updateAll(remaining)
        documentDao.updatePageCount(documentId, remaining.size, clockMs())
    }

    override suspend fun recordExportStub(
        documentId: String,
        format: ExportFormat,
        mode: String,
        filePath: String,
        status: ExportStatus
    ): ExportRecord = withContext(dispatchers.io) {
        val record = ExportRecord(
            id = UUID.randomUUID().toString(),
            documentId = documentId,
            format = format,
            mode = mode,
            filePath = filePath,
            createdAtEpochMs = clockMs(),
            status = status
        )
        exportDao.upsert(record.toEntity())
        record
    }
}
