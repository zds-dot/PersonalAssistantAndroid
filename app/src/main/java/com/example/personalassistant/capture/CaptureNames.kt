package com.example.personalassistant.capture

import java.io.File

// The user edits the stem only. Keep dots in names such as "课程 1.2".
internal fun captureStem(input: String, extension: String): String {
    val name = input.trim().trimEnd('.', ' ')
    val stem = if (name.endsWith(".$extension", ignoreCase = true)) name.dropLast(extension.length + 1) else name
    return stem.replace(Regex("""[\\/:*?"<>|\p{Cc}]"""), "_")
        .take(90).dropLastWhile { it.isHighSurrogate() }.trim().trimEnd('.', ' ')
}

// MediaStore resolves collisions on insertion. Private folders and older Android need their own check.
internal fun availableCaptureFile(folder: File, name: String): File {
    var candidate = File(folder, name)
    var number = 1
    while (candidate.exists()) {
        candidate = File(folder, "${name.substringBeforeLast('.')} (${number++}).${name.substringAfterLast('.')}")
    }
    return candidate
}
