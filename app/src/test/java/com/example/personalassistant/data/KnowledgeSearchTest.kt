package com.example.personalassistant.data

import org.junit.Assert.*
import org.junit.Test

class KnowledgeSearchTest {
    private val query = "帮我找一张红色抹胸绿色大袖侧身挥袖的汉服女生，好像是B站封面"

    @Test fun preservesRelationsEvenWhenPlatformMemoryIsWrong() {
        val search = requireNotNull(KnowledgeSearch.parse(query))
        val target = search.match("女子半侧身，朱红裹胸，墨绿宽袖，扬袖起舞，唐制", "", "")!!
        val swapped = search.match("女子半侧身，墨绿裹胸，朱红宽袖，扬袖起舞，唐制", "哔哩哔哩", "")!!
        assertTrue(target.score > swapped.score)
        assertTrue(target.excerpt.contains("墨绿"))
        assertNull(search.match("", "哔哩哔哩", "tv.danmaku.bili.jpg"))
    }

    @Test fun distinguishesVisualEvidenceFromRepeatedOcr() {
        val search = requireNotNull(KnowledgeSearch.parse("海边打伞的女生"))
        val text = "海滩上撑伞的女孩"
        assertTrue(search.match(text, "", "")!!.score > search.match("", text.repeat(6), "")!!.score)
    }

    @Test fun literalFileNamesAndShortQueriesRemainLiteral() {
        assertNull(KnowledgeSearch.parse("红色汉服.jpg"))
        assertNull(KnowledgeSearch.parse("订单"))
        assertNull(KnowledgeSearch.parse("   "))
    }

    @Test fun modelExpansionCanFindNewWordsButRanksBelowOriginalEvidence() {
        val search = requireNotNull(KnowledgeSearch.parse("雪地里撑伞", listOf("冬日纸伞", "冬日纸伞")))
        val direct = search.match("下雪时打伞", "", "")!!
        val related = search.match("冬日纸伞", "", "")!!
        assertTrue(direct.score > related.score)
    }

    @Test fun findsParaphrasedMeetingInLongTranscript() {
        val plan = requireNotNull(KnowledgeSearch.parse("帮我找上次会议提到的租房预算"))
        val hit = plan.match("", "", "", "开场白".repeat(800) + "例会讨论租金和经费")!!
        assertTrue(hit.excerpt.contains("租金"))
        assertNull(plan.match("", "", "", "今天只有一次会议"))
    }

    @Test fun arbitraryChineseWordsAndEnglishIdentifiersWorkAcrossFields() {
        val plan = requireNotNull(KnowledgeSearch.parse("青山项目 Alpha42 报价"))
        val hit = plan.match("", "产品单价见附件", "ALPHA42.pdf", "青山项目")!!
        assertTrue(hit.terms.size >= 3)
    }

    @Test fun rareCluesBreakTiesWithoutDoubleCounting() {
        val plan = requireNotNull(KnowledgeSearch.parse("报价 合同 租房"))
        val common = plan.match("", "", "", "报价合同")!!
        val rare = plan.match("", "", "", "租房合同")!!
        assertEquals(rare.score, common.score)
        assertEquals(3, plan.rank(mapOf(1 to common, 2 to common, 3 to rare), 3).first())
    }

    @Test fun fragmentCanMatchWithoutAnyImageFields() {
        val plan = requireNotNull(KnowledgeSearch.parse("房东退钱"))
        assertNotNull(plan.match("", "", "", "出租人已退费"))
        assertNull(plan.match("", "", "", "今天下雨"))
    }

    @Test fun excerptPrefersTheRelevantPassageAndPreservesOriginalCase() {
        val search = requireNotNull(KnowledgeSearch.parse("会议 Alpha42 预算"))
        val hit = search.match("", "", "", "会议开场" + "无关内容".repeat(120) + "例会 Alpha42 经费")!!
        assertTrue(hit.excerpt.contains("Alpha42"))
        assertTrue(hit.excerpt.contains("经费"))
    }
}
