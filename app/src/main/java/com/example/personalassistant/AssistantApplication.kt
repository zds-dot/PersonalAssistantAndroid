package com.example.personalassistant

import android.app.Application
import cn.zds.pocketledger.LedgerRecognition
import com.example.personalassistant.inference.CompatibleApiClient

class AssistantApplication : Application(), LedgerRecognition {
    override fun activeModelName(): String? = CompatibleApiClient(this).activeChannel()?.model

    override suspend fun readText(prompt: String): String =
        CompatibleApiClient(this).complete(prompt, maxTokens = 4096)

    override suspend fun readReceiptImage(prompt: String, jpeg: ByteArray): String? =
        CompatibleApiClient(this).completeWithImage(prompt, jpeg, maxTokens = 4096)
}
