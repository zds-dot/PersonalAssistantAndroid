package com.example.personalassistant.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.room.Room

class TrashCleanupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        val database = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db").addMigrations(splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration).build()
        try { AssetRepository(applicationContext, database.assetDao()).cleanupExpiredTrash() }
        finally { database.close() }
        Result.success()
    } catch (_: Exception) {
        Result.retry()
    }
}
