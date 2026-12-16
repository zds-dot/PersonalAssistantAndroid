package com.example.personalassistant.semantic

/**
 * Pure-Kotlin port of the Qwen3 byte-level BPE tokenizer.
 *
 * Reads the Hugging Face `tokenizer.json` that ships with the
 * `onnx-community/Qwen3-Embedding-0.6B-ONNX` bundle (assets/embedding/tokenizer.json).
 * The rank map is built once (151,387 merges) and kept in memory so tokenizing a query or
 * chunk only walks the merge table for the handful of words it contains.
 */
class QwenBpeTokenizer(
    private val vocab: Map<String, Int>,
    private val ranks: Map<Pair<String, String>, Int>,
    private val specialIds: Map<String, Int>
) {

    companion object {
        /** Special tokens used by Qwen3. */
        const val EOS_TOKEN = "<|im_end|>"
        const val ENDOFTEXT_TOKEN = "<|endoftext|>"

        // Pre-tokenization regex from tokenizer.json (Qwen2/Qwen3 family).
        private val PRETOKEN_REGEX = Regex(
            """(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\r\n\p{L}\p{N}]?\p{L}+|\p{N}| ?[^\s\p{L}\p{N}]+[\r\n]*|\s*[\r\n]+|\s+(?!\S)|\s+"""
        )

        private fun bytesToUnicode(): Map<Int, Char> {
            val bs = mutableListOf<Int>()
            for (i in '!'.code..'~'.code) bs.add(i)
            for (i in 0xA1..0xAC) bs.add(i)
            for (i in 0xAE..0xFF) bs.add(i)
            val cs = bs.toMutableList()
            var n = 0
            for (b in 0..255) {
                if (b !in bs) {
                    bs.add(b)
                    cs.add(256 + n)
                    n++
                }
            }
            val map = HashMap<Int, Char>(256)
            for (i in bs.indices) map[bs[i]] = cs[i].toChar()
            return map
        }

        /** Byte -> printable unicode char used by GPT-2 byte-level BPE. */
        val BYTE_TO_CHAR: Map<Int, Char> = bytesToUnicode()

        fun parse(json: String): QwenBpeTokenizer {
            val root = org.json.JSONObject(json)
            val model = root.getJSONObject("model")
            val vocabObj = model.getJSONObject("vocab")
            val vocab = HashMap<String, Int>(vocabObj.length() * 2)
            val keys = vocabObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                vocab[k] = vocabObj.getInt(k)
            }
            val mergesArr = model.getJSONArray("merges")
            val ranks = HashMap<Pair<String, String>, Int>(mergesArr.length() * 2)
            for (i in 0 until mergesArr.length()) {
                val pair = mergesArr.get(i)
                if (pair is org.json.JSONArray && pair.length() >= 2) {
                    ranks[pair.getString(0) to pair.getString(1)] = i
                } else {
                    val s = pair.toString()
                    val sp = s.indexOf(' ')
                    if (sp > 0) ranks[s.substring(0, sp) to s.substring(sp + 1)] = i
                }
            }
            // Added tokens (<|endoftext|>, <|im_start|>, ...) are not in the BPE vocab; they carry
            // explicit ids (151643+) in tokenizer.json's added_tokens array.
            val added = HashMap<String, Int>()
            val addedArr = root.optJSONArray("added_tokens")
            if (addedArr != null) {
                for (i in 0 until addedArr.length()) {
                    val t = addedArr.optJSONObject(i) ?: continue
                    val content = t.optString("content", "")
                    if (content.isNotEmpty()) added[content] = t.optInt("id", -1)
                }
            }
            return QwenBpeTokenizer(vocab, ranks, added)
        }
    }

    /** Encode text into token ids; special tokens such as <|im_end|> are recognized. */
    fun encode(text: String): IntArray {
        val ids = ArrayList<Int>(text.length / 2 + 8)
        val normalized = text.replace("\r\n", "\n")
        for (match in PRETOKEN_REGEX.findAll(normalized)) {
            val piece = match.value
            if (piece.isEmpty()) continue
            val sid = specialIds[piece]
            if (sid != null) { ids.add(sid); continue }
            // Byte-level: represent each UTF-8 byte with its printable char
            val bytes = piece.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder(bytes.size)
            for (b in bytes) sb.append(BYTE_TO_CHAR[b.toInt() and 0xFF] ?: '?')
            val word = sb.toString()
            if (word.isEmpty()) continue
            var symbols = word.map { it.toString() }
            if (symbols.size > 1) {
                var merged = true
                while (merged) {
                    merged = false
                    var bestRank = Int.MAX_VALUE
                    var bestIndex = -1
                    for (i in 0 until symbols.size - 1) {
                        val r = ranks[symbols[i] to symbols[i + 1]] ?: continue
                        if (r < bestRank) { bestRank = r; bestIndex = i }
                    }
                    if (bestIndex >= 0) {
                        val newSym = symbols[bestIndex] + symbols[bestIndex + 1]
                        val next = ArrayList<String>(symbols.size - 1)
                        var i = 0
                        while (i < symbols.size) {
                            if (i == bestIndex) { next.add(newSym); i += 2 } else { next.add(symbols[i]); i += 1 }
                        }
                        symbols = next
                        merged = true
                    }
                }
            }
            for (sym in symbols) {
                val id = vocab[sym]
                if (id != null) ids.add(id)
                else for (c in sym) vocab[c.toString()]?.let { ids.add(it) }
            }
        }
        return ids.toIntArray()
    }

    fun specialId(content: String): Int? = specialIds[content]
}
