package com.example.personalassistant.extension

import android.net.Uri

/** Reserved contracts for later phases. P1-P3 implementations are intentionally absent in P0. */
data class AssetReference(val id: Long, val uri: Uri, val displayName: String, val category: String)
interface SemanticIndexer { suspend fun enqueue(asset: AssetReference); suspend fun remove(assetId: Long) }
interface SemanticSearch { suspend fun search(query: String, limit: Int): List<AssetReference> }
interface CaptureProvider { suspend fun captureCurrentContext(): AssetReference? }
interface AutomationAgent { suspend fun execute(goal: String): AutomationResult }
data class AutomationResult(val success: Boolean, val summary: String, val requiresConfirmation: Boolean = false)
