package com.example.personalassistant

import android.app.Application
import android.graphics.Bitmap
import cn.zds.pocketledger.LedgerRecognition
import com.example.personalassistant.inference.CompatibleApiClient

class AssistantApplication : Application(), LedgerRecognition {
    override fun canReadImages(): Boolean = CompatibleApiClient(this).activeImageChannel() != null

    override suspend fun readImage(image: Bitmap): String =
        CompatibleApiClient(this).transcribeImage(image, maxTokens = 2500)

    override suspend fun readText(prompt: String): String =
        CompatibleApiClient(this).complete(prompt, maxTokens = 4096)
}
