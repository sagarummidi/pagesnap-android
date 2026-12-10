package com.pagesnap.scanner.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.pagesnap.scanner.core.common.ProcessingStage
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentDao {
    @Query("SELECT * FROM documents WHERE deletedAtEpochMs IS NULL ORDER BY updatedAtEpochMs DESC")
    fun observeActiveDocuments(): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE id = :documentId LIMIT 1")
    suspend fun getById(documentId: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE id = :documentId LIMIT 1")
    fun observeById(documentId: String): Flow<DocumentEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(document: DocumentEntity)

    @Query("UPDATE documents SET title = :newTitle, updatedAtEpochMs = :updatedAt WHERE id = :documentId")
    suspend fun rename(documentId: String, newTitle: String, updatedAt: Long)

    @Query("UPDATE documents SET pageCount = :count, updatedAtEpochMs = :updatedAt WHERE id = :documentId")
    suspend fun updatePageCount(documentId: String, count: Int, updatedAt: Long)

    @Query("UPDATE documents SET status = :status, updatedAtEpochMs = :updatedAt WHERE id = :documentId")
    suspend fun updateStatus(documentId: String, status: ProcessingStage, updatedAt: Long)

    @Query("DELETE FROM documents WHERE id = :documentId")
    suspend fun deleteById(documentId: String)
}

@Dao
interface PageDao {
    @Query("SELECT * FROM pages WHERE documentId = :documentId ORDER BY pageIndex ASC")
    fun observePages(documentId: String): Flow<List<PageEntity>>

    @Query("SELECT * FROM pages WHERE documentId = :documentId ORDER BY pageIndex ASC")
    suspend fun getPages(documentId: String): List<PageEntity>

    @Query("SELECT * FROM pages WHERE id = :pageId LIMIT 1")
    suspend fun getById(pageId: String): PageEntity?

    @Query("SELECT * FROM pages WHERE id = :pageId LIMIT 1")
    fun observeById(pageId: String): Flow<PageEntity?>

    @Query("SELECT COUNT(*) FROM pages WHERE documentId = :documentId")
    suspend fun countForDocument(documentId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(page: PageEntity)

    @Update
    suspend fun update(page: PageEntity)

    @Update
    suspend fun updateAll(pages: List<PageEntity>)

    @Query("DELETE FROM pages WHERE id = :pageId")
    suspend fun deleteById(pageId: String)
}

@Dao
interface OcrBlockDao {
    @Query("SELECT * FROM ocr_blocks WHERE pageId = :pageId ORDER BY readingOrder ASC")
    suspend fun getByPageId(pageId: String): List<OcrBlockEntity>

    @Query("SELECT * FROM ocr_blocks WHERE pageId = :pageId ORDER BY readingOrder ASC")
    fun observeByPageId(pageId: String): Flow<List<OcrBlockEntity>>

    @Query("""
        SELECT o.* FROM ocr_blocks o
        INNER JOIN pages p ON p.id = o.pageId
        WHERE p.documentId = :documentId
        ORDER BY p.pageIndex ASC, o.readingOrder ASC
    """)
    suspend fun getByDocumentId(documentId: String): List<OcrBlockEntity>

    @Query("""
        SELECT DISTINCT p.documentId FROM ocr_blocks o
        INNER JOIN pages p ON p.id = o.pageId
        WHERE o.text LIKE '%' || :query || '%' COLLATE NOCASE
    """)
    suspend fun searchDocumentIdsByOcrText(query: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(blocks: List<OcrBlockEntity>)

    @Query("DELETE FROM ocr_blocks WHERE pageId = :pageId")
    suspend fun deleteForPage(pageId: String)
}

@Dao
interface ExportDao {
    @Query("SELECT * FROM exports WHERE documentId = :documentId ORDER BY createdAtEpochMs DESC")
    fun observeExports(documentId: String): Flow<List<ExportEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(exportEntity: ExportEntity)
}
