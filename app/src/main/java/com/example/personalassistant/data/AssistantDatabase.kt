package com.example.personalassistant.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [Asset::class, AssetChunk::class], version = 11, exportSchema = false)
abstract class AssistantDatabase : RoomDatabase() {
    abstract fun assetDao(): AssetDao
    abstract fun semanticDao(): SemanticDao
}

internal val assetChunksMigration = object : androidx.room.migration.Migration(9, 10) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `asset_chunks` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `assetId` INTEGER NOT NULL,
                `chunkIndex` INTEGER NOT NULL,
                `text` TEXT NOT NULL,
                `vector` BLOB NOT NULL,
                `dim` INTEGER NOT NULL,
                `createdAt` INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_asset_chunks_assetId` ON `asset_chunks` (`assetId`)")
    }
}

internal val visualDescriptionMigration = object : androidx.room.migration.Migration(10, 11) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE assets ADD COLUMN visualDescription TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE assets ADD COLUMN visualIndexedAt INTEGER")
    }
}

internal val splitOfficeMigration = object : androidx.room.migration.Migration(4, 5) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("""
            UPDATE assets SET category = CASE
                WHEN lower(displayName) LIKE '%.xls' OR lower(displayName) LIKE '%.xlsx'
                    OR lower(displayName) LIKE '%.ods' THEN 'EXCEL'
                WHEN lower(displayName) LIKE '%.ppt' OR lower(displayName) LIKE '%.pptx'
                    OR lower(displayName) LIKE '%.odp' THEN 'PPT'
                WHEN lower(displayName) LIKE '%.doc' OR lower(displayName) LIKE '%.docx'
                    OR lower(displayName) LIKE '%.odt' THEN 'WORD'
                WHEN lower(mimeType) LIKE '%spreadsheetml%' OR lower(mimeType) = 'application/vnd.ms-excel' THEN 'EXCEL'
                WHEN lower(mimeType) LIKE '%presentationml%' OR lower(mimeType) = 'application/vnd.ms-powerpoint' THEN 'PPT'
                WHEN lower(mimeType) LIKE '%wordprocessingml%' OR lower(mimeType) = 'application/msword' THEN 'WORD'
                ELSE 'OTHER'
            END WHERE category = 'OFFICE'
        """.trimIndent())
    }
}
internal val sourceFolderMigration = object : androidx.room.migration.Migration(5, 6) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE assets ADD COLUMN sourceFolder TEXT")
    }
}
internal val imageLabelsMigration = object : androidx.room.migration.Migration(6, 7) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE assets ADD COLUMN visionLabels TEXT NOT NULL DEFAULT ''")
    }
}
internal val imageDescriptionMigration = object : androidx.room.migration.Migration(7, 8) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE assets ADD COLUMN imageDescription TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE assets SET lastIndexedAt = NULL WHERE category = 'IMAGE'")
    }
}
internal val searchableTextMigration = object : androidx.room.migration.Migration(8, 9) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE assets ADD COLUMN searchableText TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE assets SET lastIndexedAt = NULL WHERE category IN ('TEXT', 'WORD', 'EXCEL', 'PPT')")
    }
}
