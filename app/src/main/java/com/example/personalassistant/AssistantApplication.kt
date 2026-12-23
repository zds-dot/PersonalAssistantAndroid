package com.example.personalassistant

import android.app.Application
import cn.zds.pocketledger.LedgerRecognition
import com.example.personalassistant.inference.CompatibleApiClient

class AssistantApplication : Application(), LedgerRecognition {
    override suspend fun readText(prompt: String): String =
        CompatibleApiClient(this).complete(prompt, maxTokens = 4096)
}
