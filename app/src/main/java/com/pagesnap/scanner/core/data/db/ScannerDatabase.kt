package com.pagesnap.scanner.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.data.model.EnhancementProfile
import com.pagesnap.scanner.core.data.model.ExportFormat
import com.pagesnap.scanner.core.data.model.ExportStatus
import com.pagesnap.scanner.core.data.model.ReadingDirection

class ScannerTypeConverters {
    @TypeConverter fun fromReadingDirection(v: ReadingDirection): String = v.name
    @TypeConverter fun toReadingDirection(v: String): ReadingDirection = ReadingDirection.valueOf(v)

    @TypeConverter fun fromProcessingStage(v: ProcessingStage): String = v.name
    @TypeConverter fun toProcessingStage(v: String): ProcessingStage = ProcessingStage.valueOf(v)

    @TypeConverter fun fromEnhancementProfile(v: EnhancementProfile): String = v.name
    @TypeConverter fun toEnhancementProfile(v: String): EnhancementProfile = EnhancementProfile.valueOf(v)

    @TypeConverter fun fromExportFormat(v: ExportFormat): String = v.name
    @TypeConverter fun toExportFormat(v: String): ExportFormat = ExportFormat.valueOf(v)

    @TypeConverter fun fromExportStatus(v: ExportStatus): String = v.name
    @TypeConverter fun toExportStatus(v: String): ExportStatus = ExportStatus.valueOf(v)
}

@Database(
    entities = [
        DocumentEntity::class,
        PageEntity::class,
        OcrBlockEntity::class,
        ExportEntity::class
    ],
    version = 2,
    exportSchema = true
)
@TypeConverters(ScannerTypeConverters::class)
abstract class ScannerDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao
    abstract fun pageDao(): PageDao
    abstract fun ocrBlockDao(): OcrBlockDao
    abstract fun exportDao(): ExportDao

    companion object {
        const val DB_NAME = "pagesnap_scanner.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pages ADD COLUMN rotationDegrees INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun build(context: Context): ScannerDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                ScannerDatabase::class.java,
                DB_NAME
            )
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
