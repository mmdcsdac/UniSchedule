package com.unischedule.review.importer

import com.unischedule.review.model.PackFormatException
import com.unischedule.review.model.QuestionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 题库解析 / 校验 / 去重。
 *
 * 锁住的重点全部来自需求 1 的校验清单：schema 版本、type、answer 与 options 的关系、
 * option_explanations 的 key 集合、以及「一道题不合格就整题丢掉」。
 */
class QuestionPackParserTest {

    // ---------------- 合法路径 ----------------

    @Test
    fun `合法单选题 解析出选项与逐项解析`() {
        val parsed = QuestionPackParser.parse(
            """
            {
              "schema_version": 3,
              "pack": {"pack_id": "p1", "pack_name": "内科期末", "author": "AI"},
              "questions": [
                {
                  "id": "q1",
                  "course": "内科学",
                  "type": "single_choice",
                  "stem": "心梗最早升高的标志物是？",
                  "options": ["肌钙蛋白", "CK-MB", "肌红蛋白", "LDH"],
                  "answer": "肌红蛋白",
                  "option_explanations": {
                    "肌钙蛋白": "特异性最高，但升高晚",
                    "CK-MB": "4 小时升高",
                    "肌红蛋白": "1-2 小时最早升高",
                    "LDH": "不特异"
                  },
                  "tip": "最早 vs 最特异要分清",
                  "tags": ["心梗", "标志物"],
                  "difficulty": 3
                }
              ]
            }
            """.trimIndent()
        )

        assertEquals(1, parsed.valid.size)
        val q = parsed.valid.single()
        assertEquals("q1", q.id)
        assertEquals("内科学", q.course)
        assertEquals(QuestionType.SINGLE, q.type)
        assertEquals(listOf("肌钙蛋白", "CK-MB", "肌红蛋白", "LDH"), q.options)
        assertEquals(listOf("肌红蛋白"), q.answer)
        assertEquals("1-2 小时最早升高", q.explanations["肌红蛋白"])
        assertEquals(listOf("心梗", "标志物"), q.tags)
        assertEquals(3, q.difficulty)
        assertEquals("内科期末", parsed.meta.packName)
        assertEquals("p1", parsed.meta.packId)
    }

    @Test
    fun `总解析 名词解释与原理可解析`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科学","type":"single_choice","stem":"房颤的心电图特点",
               "options":["A","B"],"answer":"A",
               "option_explanations":{"A":"a","B":"b"},
               "terms":{"f 波":"心房快速不规则的颤动波","RR 间期":"相邻 QRS 间隔"},
               "principle":"微折返形成多个小波，房室结不规则下传导致心室律绝对不齐。"}
            ]}
            """.trimIndent()
        )

        val q = parsed.valid.single()
        assertEquals(2, q.terms.size)
        assertEquals("心房快速不规则的颤动波", q.terms["f 波"])
        assertTrue(q.principle!!.contains("微折返"))
    }

    @Test
    fun `没有总解析字段时为 null 不影响解析`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科学","type":"single_choice","stem":"题",
               "options":["A","B"],"answer":"A",
               "option_explanations":{"A":"a","B":"b"}}
            ]}
            """.trimIndent()
        )
        val q = parsed.valid.single()
        assertTrue(q.terms.isEmpty())
        assertEquals(null, q.principle)
    }

    @Test
    fun `知识体系与整体解释可解析`() {        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"物理诊断学","type":"single_choice","stem":"题",
               "chapter":"第三章 腹部检查","lesson_index":7,
               "options":["A","B"],"answer":"A",
               "option_explanations":{"A":"a","B":"b"},
               "overall_explanation":"本题考的是腹膜刺激征的机制链。"}
            ]}
            """.trimIndent()
        )

        val q = parsed.valid.single()
        assertEquals("第三章 腹部检查", q.chapter)
        assertEquals(7, q.lessonIndex)
        assertEquals("本题考的是腹膜刺激征的机制链。", q.overallExplanation)
    }

    @Test
    fun `旧题库没有新字段也能正常解析`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科学","type":"single_choice","stem":"老格式的题",
               "options":["A","B"],"answer":"A",
               "option_explanations":{"A":"a","B":"b"}}
            ]}
            """.trimIndent()
        )

        val q = parsed.valid.single()
        assertEquals(null, q.chapter)
        assertEquals(null, q.lessonIndex)
        assertEquals(null, q.overallExplanation)
    }

    @Test
    fun `课时序号非法时当作没填 而不是整题作废`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科学","type":"single_choice","stem":"题",
               "lesson_index":0,
               "options":["A","B"],"answer":"A",
               "option_explanations":{"A":"a","B":"b"}}
            ]}
            """.trimIndent()
        )

        assertEquals(1, parsed.valid.size)
        assertEquals(null, parsed.valid.single().lessonIndex)
    }

    @Test
    fun `Markdown 代码块包裹也能解析`() {
        val raw = """
            这是 AI 生成的题库，请导入：

            ```json
            {
              "schema_version": 3,
              "questions": [
                {"course":"药理学","type":"single_choice","stem":"阿司匹林机制？",
                 "options":["抑制COX","抑制ACE"],"answer":"抑制COX",
                 "option_explanations":{"抑制COX":"对的","抑制ACE":"错的"}}
              ]
            }
            ```

            以上。
        """.trimIndent()

        val parsed = QuestionPackParser.parse(raw)
        assertEquals(1, parsed.valid.size)
        assertEquals("药理学", parsed.valid.single().course)
    }

    @Test
    fun `知识卡无需 options 和逐项解析`() {
        val parsed = QuestionPackParser.parse(
            """
            {
              "schema_version": 3,
              "questions": [
                {
                  "course": "诊断学",
                  "type": "knowledge_card",
                  "stem": "Murphy 征",
                  "content": "检查者按压右上腹，嘱患者深吸气，胆囊触痛致吸气中止为阳性。",
                  "tip": "急性胆囊炎",
                  "tags": ["体征"]
                }
              ]
            }
            """.trimIndent()
        )

        assertEquals(1, parsed.valid.size)
        val card = parsed.valid.single()
        assertEquals(QuestionType.CARD, card.type)
        assertTrue(card.options.isEmpty())
        assertTrue(card.answer.isEmpty())
        assertTrue(card.explanations.isEmpty())
        assertEquals("急性胆囊炎", card.tip)
        assertNotNull(card.content)
    }

    @Test
    fun `缺 id 时按 content_hash 派生 且两次解析一致`() {
        val json = """
            {"schema_version":3,"questions":[
              {"course":"外科学","type":"single_choice","stem":"阑尾炎典型压痛位置？",
               "options":["麦氏点","墨菲点"],"answer":"麦氏点",
               "option_explanations":{"麦氏点":"右髂前上棘与脐连线中外1/3","墨菲点":"胆囊"}}
            ]}
        """.trimIndent()

        val first = QuestionPackParser.parse(json).valid.single()
        val second = QuestionPackParser.parse(json).valid.single()
        assertEquals(first.id, second.id)
        assertEquals(first.contentHash, second.contentHash)
        assertTrue(first.id.startsWith("q_"))
    }

    @Test
    fun `多选 answer 按原始选项顺序存放`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"生理学","type":"multiple_choice","stem":"哪些是兴奋性递质？",
               "options":["谷氨酸","GABA","天冬氨酸","甘氨酸"],
               "answer":["天冬氨酸","谷氨酸"],
               "option_explanations":{"谷氨酸":"兴奋性","GABA":"抑制性","天冬氨酸":"兴奋性","甘氨酸":"抑制性"}}
            ]}
            """.trimIndent()
        )

        // answer 传进来是 ["天冬氨酸","谷氨酸"]，存储要按 options 的顺序
        assertEquals(listOf("谷氨酸", "天冬氨酸"), parsed.valid.single().answer)
    }

    // ---------------- 校验失败路径 ----------------

    @Test
    fun `schema_version 不是 3 抛格式错误`() {
        val e = runCatching {
            QuestionPackParser.parse("""{"schema_version":2,"questions":[]}""")
        }.exceptionOrNull()
        assertTrue(e is PackFormatException)
        assertTrue(e!!.message!!.contains("schema_version"))
    }

    @Test
    fun `缺少 schema_version 抛格式错误`() {
        val e = runCatching {
            QuestionPackParser.parse("""{"questions":[{"type":"knowledge_card","content":"x"}]}""")
        }.exceptionOrNull()
        assertTrue(e is PackFormatException)
    }

    @Test
    fun `首字符不是大括号且没有代码块 抛格式错误`() {
        val e = runCatching { QuestionPackParser.parse("抱歉，我无法生成这份题库。") }.exceptionOrNull()
        assertTrue(e is PackFormatException)
    }

    @Test
    fun `单选 answer 不在 options 内 标记不合格并给出原因`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"id":"bad1","course":"内科","type":"single_choice","stem":"题",
               "options":["A","B"],"answer":"C",
               "option_explanations":{"A":"a","B":"b"}},
              {"id":"ok","course":"内科","type":"single_choice","stem":"题2",
               "options":["A","B"],"answer":"A",
               "option_explanations":{"A":"a","B":"b"}}
            ]}
            """.trimIndent()
        )

        assertEquals(1, parsed.valid.size)
        assertEquals(1, parsed.invalid.size)
        val bad = parsed.invalid.single()
        assertEquals(1, bad.index)
        assertEquals("bad1", bad.id)
        assertTrue(bad.reasons.any { it.contains("不在 options 内") })
    }

    @Test
    fun `多选 answer 少于一目 视为不合格`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科","type":"multiple_choice","stem":"题",
               "options":["A","B","C"],"answer":["A"],
               "option_explanations":{"A":"a","B":"b","C":"c"}}
            ]}
            """.trimIndent()
        )
        assertEquals(0, parsed.valid.size)
        assertTrue(parsed.invalid.single().reasons.any { it.contains("至少要有 2 项") })
    }

    @Test
    fun `option_explanations 缺项 不合格`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科","type":"single_choice","stem":"题",
               "options":["A","B","C"],"answer":"A",
               "option_explanations":{"A":"a","B":"b"}}
            ]}
            """.trimIndent()
        )
        assertEquals(0, parsed.valid.size)
        assertTrue(parsed.invalid.single().reasons.any { it.contains("缺少选项") && it.contains("C") })
    }

    @Test
    fun `option_explanations 多出选项 不合格`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科","type":"single_choice","stem":"题",
               "options":["A","B"],"answer":"A",
               "option_explanations":{"A":"a","B":"b","D":"d"}}
            ]}
            """.trimIndent()
        )
        assertEquals(0, parsed.valid.size)
        assertTrue(parsed.invalid.single().reasons.any { it.contains("多出选项") })
    }

    @Test
    fun `空 options 不合格`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科","type":"single_choice","stem":"题","options":[],"answer":"A",
               "option_explanations":{}}
            ]}
            """.trimIndent()
        )
        assertEquals(0, parsed.valid.size)
        assertTrue(parsed.invalid.single().reasons.any { it.contains("选项为空") })
    }

    @Test
    fun `type 非法 不合格`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科","type":"fill_blank","stem":"题","options":["A"],"answer":"A",
               "option_explanations":{"A":"a"}}
            ]}
            """.trimIndent()
        )
        assertEquals(0, parsed.valid.size)
        assertTrue(parsed.invalid.single().reasons.any { it.contains("type 非法") })
    }

    @Test
    fun `缺题干 不合格`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"course":"内科","type":"single_choice","options":["A","B"],"answer":"A",
               "option_explanations":{"A":"a","B":"b"}}
            ]}
            """.trimIndent()
        )
        assertEquals(0, parsed.valid.size)
        assertTrue(parsed.invalid.single().reasons.any { it.contains("题干") })
    }

    @Test
    fun `文件内重复题 只保留第一道并计入重复`() {
        val dup = """
            {"id":"same","course":"内科","type":"single_choice","stem":"同一个题干",
             "options":["A","B"],"answer":"A",
             "option_explanations":{"A":"a","B":"b"}}
        """.trimIndent()
        val parsed = QuestionPackParser.parse(
            """{"schema_version":3,"questions":[$dup,$dup]}"""
        )

        assertEquals(1, parsed.valid.size)
        assertEquals(1, parsed.duplicatesInFile.size)
        assertEquals(2, parsed.totalCount)
    }

    @Test
    fun `缺课程名时归到未分类`() {
        val parsed = QuestionPackParser.parse(
            """
            {"schema_version":3,"questions":[
              {"type":"knowledge_card","stem":"没有课程","content":"正文"}
            ]}
            """.trimIndent()
        )
        assertEquals(QuestionPackParser.UNKNOWN_COURSE, parsed.valid.single().course)
    }
}
