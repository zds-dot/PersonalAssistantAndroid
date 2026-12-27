package com.example.personalassistant.data

data class SearchChunkRow(val cursorId: Long, val assetId: Long, val text: String)

data class SearchRecord(val id: Long, val visualDescription: String, val ocr: String, val metadata: String, val body: String)

/** Search only the existing local index. Each clue contributes once, even across duplicate fields. */
internal class KnowledgeSearch private constructor(
    private val clues: List<Clue>,
    private val bindings: List<Pair<Clue, Clue>>,
    private val rewrites: List<String>,
) {
    private data class Clue(val words: List<String>, val weight: Int, val color: Boolean = false)
    data class Hit(val score: Int, val excerpt: String, val terms: Set<String>, val source: String)

    /** Document frequency is computed across matched resources, once per clue per resource. */
    fun <K> rank(hits: Map<K, Hit>, total: Int): List<K> {
        val frequency = hits.values.asSequence().flatMap { it.terms.asSequence() }.groupingBy { it }.eachCount()
        val weights = frequency.mapValues { (_, count) -> kotlin.math.ln((total + 1.0) / (count + 1.0)).coerceIn(0.0, 5.0) }
        val scores = hits.keys.associateWith { key ->
            val hit = hits.getValue(key)
            hit.score + hit.terms.sumOf { weights.getValue(it) }
        }
        return hits.keys.sortedByDescending { scores.getValue(it) }
    }

    companion object {
        private val palette = listOf("红色|朱红|绯红|绛红|酒红|大红|赤红|红", "绿色|墨绿|深绿|翠绿|青绿|碧绿|草绿|绿",
            "蓝色|深蓝|天蓝|藏蓝|蓝", "白色|雪白|米白|白", "黑色|纯黑|乌黑|黑", "黄色|明黄|金黄|黄",
            "紫色|淡紫|深紫|紫", "粉色|粉红|浅粉|粉", "橙色|橘色|橙", "灰色|银灰|灰")
        private val concepts = listOf(
            "会议|例会|开会|会谈|研讨会", "截止|到期|期限|最晚|截止日期|deadline",
            "报价|报个价|询价|价格表|单价", "预算|经费|开支计划|预算金额",
            "报销|报账|报销单", "发票|开票|电子发票", "退款|退钱|退回款项|退费|原路退回",
            "付款|支付|付钱|实付|扣款", "收款|到账|入账|收钱", "转账|转款|汇款",
            "合同|合约|协议书", "租房|房租|租赁|租金", "房东|出租方|出租人",
            "快递|物流|运单|包裹", "高铁|火车|动车|列车", "机票|航班|飞机",
            "上课|课堂|授课|讲课", "考试|测验|期末考", "笔记|摘录|读书笔记",
            "任务|待办|要办的事|行动项", "总结|小结|摘要|概括", "演示文稿|幻灯片|ppt",
            "录音|语音|音频|录音转写", "聊天|对话|聊天记录", "账单|流水|交易明细",
            "汉服|古装|古风服饰|唐装|唐制|宋制|明制|诃子裙|诃子|訶子裙|訶子", "抹胸|抹胸裙|齐胸|裹胸|胸衣|胸前",
            "大袖|宽袖|衣袖|袖子|袖口|长袖|广袖|水袖|袖袍|大袖衫|袖", "外披|外搭|外衫|外袍|披帛|披肩|罩衫",
            "挥袖|甩袖|挥舞衣袖|挥动衣袖|扬袖|拂袖|挥动袖子|挥舞袖子|舞袖|挥衣袖|甩衣袖",
            "伸手|伸出手|伸展手臂|手臂伸展|伸出胳膊|伸出手臂|张开双臂|抬手|扬手|挥手",
            "半侧面|半侧身|侧身|侧脸|侧面|侧着身|侧颜|侧对", "女生|女孩|女子|女性|女人|姑娘|少女|美女|小姐姐",
            "男生|男孩|男子|男性|男人|小伙", "哔哩哔哩|哔站|b站|bilibili|danmaku.bili",
            "封面|缩略图|推荐卡片|推荐视频", "抖音|douyin|ugc.aweme", "微信|wechat|com.tencent.mm",
            "婚纱|新娘|婚礼|婚纱照", "跳舞|起舞|舞蹈|舞姿|翩翩起舞", "海边|海滩|沙滩|海岸",
            "夕阳|日落|落日|晚霞", "猫咪|小猫|猫猫|猫", "小狗|狗狗|犬|狗", "骑车|骑行|骑自行车",
            "雨伞|撑伞|打伞|油纸伞", "雪景|下雪|雪地|大雪", "花朵|鲜花|花卉", "山水|山景|山峰|山林",
        )
        private val groups = (palette + concepts).map { it.split('|') }
        private val lookup = groups.flatMapIndexed { index, words -> words.map { it to index } }.toMap()
        private val vocabulary = Regex(lookup.keys.sortedByDescending(String::length).joinToString("|") { Regex.escape(it) })
        private val fillers = Regex("帮忙|给我|帮我|关于|上次|以前|之前|有没有|提到过|提到了|说过|说的|那份|一份|一段|那段|那个|资源库|文件里|文档|文件|视频里|找一下|搜一下|查找|寻找|搜索|找找|我记得|之前|一张|那张|那个|这个|穿着|穿了|一个|里面|应该是|可能是|好像是|好像|似乎|截图|图片|照片|画面|相册|回收站|[的了啊吗在是有和把给我找搜]|[\\s，。！？、,.!?]+")
        private val uncertain = Regex("可能|好像|似乎|大概|也许|仿佛")
        private val fragments = Regex("[一-鿿]{2,}|[a-z0-9_]{2,}")
        private val boundary = Regex("[，。；、,;！!?？\\n]")
        private val generic = setOf("女生", "男生", "哔哩哔哩", "封面", "抖音", "微信", "演示文稿", "录音", "聊天")

        fun parse(raw: String, expansions: List<String> = emptyList()): KnowledgeSearch? {
            val query = raw.trim().lowercase().take(400)
            if (query.length < 2 || query.contains(Regex("\\.[a-z0-9]{2,5}$"))) return null
            val found = linkedMapOf<Int, Clue>()
            val pairs = mutableListOf<Pair<Clue, Clue>>()
            val other = linkedMapOf<String, Int>()
            for (part in query.split(boundary)) {
                val soft = uncertain.containsMatchIn(part)
                var previous: Pair<Int, Clue>? = null
                for (match in vocabulary.findAll(part)) {
                    val index = lookup.getValue(match.value)
                    val words = groups[index]
                    val color = index < palette.size
                    if (match.value.length == 1 && color && part.length > 1 &&
                        part.getOrNull(match.range.last + 1) in listOf('包','书','板','天','客','灯','线')) continue
                    val weight = when {
                        soft -> 2
                        words.first() in generic -> 4
                        color -> 6
                        else -> 10
                    }
                    val clue = Clue(words, weight, color)
                    if ((found[index]?.weight ?: 0) < weight) found[index] = clue
                    val prev = previous
                    if (prev != null && prev.second.color && !color && words.first() !in generic &&
                        match.range.first - prev.first <= 4) pairs.add(prev.second to clue)
                    previous = match.range.last to clue
                }
                val rest = fillers.replace(vocabulary.replace(part, " "), " ")
                for (m in fragments.findAll(rest)) {
                    val terms = if (m.value.length <= 3 || m.value.first().isAscii()) listOf(m.value) else m.value.windowed(2)
                    for (term in terms) {
                        val weight = if (soft) 2 else if (term.length > 2) 9 else 5
                        other[term] = maxOf(other[term] ?: 0, weight)
                    }
                }
            }
            val clues = found.values + other.entries.take(32).map { Clue(listOf(it.key), it.value) }
            if (clues.isEmpty() || (found.isEmpty() && other.size <= 1 && expansions.isEmpty())) return null
            val rewrites = expansions.asSequence().map { it.trim().lowercase() }
                .filter { it.length in 3..100 && it != query }.distinct().take(6).toList()
            return KnowledgeSearch(clues, pairs.distinct(), rewrites)
        }

        private fun Char.isAscii() = code < 128
    }

    fun match(visual: String, ocr: String, metadata: String, body: String = ""): Hit? {
        val document = body.lowercase()
        val terms = linkedSetOf<String>()
        var source = "相关片段"
        val picture = visual.lowercase()
        val words = ocr.lowercase()
        val names = metadata.lowercase()
        var score = 0
        var matched = 0
        var best = 0
        var strongest = 0
        var proximity = 0
        var excerpt = ""
        for (clue in clues) {
            val evidence = when {
                clue.words.any(picture::contains) -> picture
                clue.words.any(document::contains) -> document
                clue.words.any(names::contains) -> names
                clue.words.any(words::contains) -> words
                else -> continue
            }
            val points = clue.weight * when (evidence) {
                picture, document -> 3
                names -> 2
                else -> 1
            }
            score += points
            strongest = maxOf(strongest, points)
            matched++
            terms.add(clue.words.first())
            // Prefer a passage that explains several clues together, even deep in a transcript.
            val start = clue.words.minOf { evidence.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
            val raw = when (evidence) {
                picture -> visual
                document -> body
                names -> metadata
                else -> ocr
            }
            var position = start
            var attempts = 0
            while (position >= 0 && attempts++ < 12) {
                val left = maxOf(0, position - 48)
                val right = minOf(position + 80, evidence.length)
                val local = evidence.substring(left, right)
                val nearby = clues.count { other -> other.words.any(local::contains) } * 2
                proximity = maxOf(proximity, nearby)
                if (points + nearby > best) {
                    best = points + nearby
                    source = when (evidence) {
                        picture -> "画面描述"
                        document -> "正文或转写"
                        names -> "文件信息"
                        else -> "识别文字"
                    }
                    excerpt = raw.substring(left.coerceAtMost(raw.length), right.coerceAtMost(raw.length)).replace('\n', ' ')
                }
                if (nearby == clues.size * 2 || right == evidence.length) break
                position = clue.words.map { evidence.indexOf(it, right) }.filter { it >= 0 }.minOrNull() ?: break
            }
        }
        val rewrite = rewrites.firstOrNull { it in picture || it in names || it in words || it in document }
        if (rewrite != null) {
            score += 8
            if (matched == 0) { excerpt = rewrite; source = "扩展词" }
        } else if (matched == 0 || (clues.size >= 3 && matched < 2) ||
            (clues.size > 1 && strongest <= 12 && clues.any { it.weight > 4 } && matched < 2)) return null
        // Reward color-to-object bindings within a short phrase. A red wall next to a
        // green dress should not outrank a red dress against a green wall.
        for ((color, item) in bindings) {
            if (color.words.none(picture::contains) || item.words.none(picture::contains)) continue
            val linked = picture.split(boundary).any { phrase ->
                item.words.any { noun ->
                    var pos = phrase.indexOf(noun)
                    while (pos >= 0) {
                        val before = phrase.substring(maxOf(0, pos - 8), pos)
                        val after = phrase.substring(pos + noun.length, minOf(phrase.length, pos + noun.length + 5))
                        if (color.words.any(before::contains) ||
                            (after.startsWith("为") || after.startsWith("是") || after.startsWith("呈")) && color.words.any(after::contains)) return@any true
                        pos = phrase.indexOf(noun, pos + noun.length)
                    }
                    false
                }
            }
            if (linked) score += color.weight * 4
        }
        return Hit(score + proximity + matched * 3, excerpt, terms, source)
    }
}
