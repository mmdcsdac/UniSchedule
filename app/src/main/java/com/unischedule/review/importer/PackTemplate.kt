package com.unischedule.review.importer

/**
 * 题库 JSON 的**官方模板**。
 *
 * 用途：题库只能由用户从外部导入（本功能完全离线、没有服务器），所以必须让
 * 「别人（或 AI）怎么写出能被本 App 接受的题库」这件事一眼看懂。
 * 导入页底部展示 [preview]（最小可读示例），两个按钮分别复制/分享 [full]（完整三题型模板）。
 *
 * 这份模板同时被 [com.unischedule.review.importer.PackTemplateTest] 拿去跑真实解析器 ——
 * 这样「文档里的示例」永远不会和校验规则脱节（改坏了测试会红）。
 */
object PackTemplate {

    /** 分享时的文件名；不含路径 */
    const val FILE_NAME = "题库模板.json"

    /**
     * 最小示例：只放一道单选题，用来在页面上展示（节省屏幕高度）。
     * 字段仍然是完整的，用户照着改就行。
     */
    val preview: String = """
{
  "schema_version": 3,
  "pack": { "pack_name": "我的题库", "author": "你的名字" },
  "questions": [
    {
      "id": "q_single_1",
      "course": "内科学",
      "type": "single_choice",
      "stem": "题干：单选题示例",
      "chapter": "第三章 冠心病",
      "lesson_index": 5,
      "options": ["选项A", "选项B", "选项C"],
      "answer": "选项A",
      "option_explanations": {
        "选项A": "为什么 A 对",
        "选项B": "为什么 B 错",
        "选项C": "为什么 C 错"
      },
      "overall_explanation": "整体解释：这道题考的是……（讲知识链/易混点，可省略）",
      "tip": "记忆点（可省略）",
      "tags": ["示例标签"],
      "difficulty": 2
    }
  ]
}
    """.trimIndent()

    /**
     * 完整模板：三种题型各一道，全部能通过校验。
     *
     * 复制/分享给 AI 时，明确告诉它「按这个结构生成」，产出可直接导入。
     */
    val full: String = """
{
  "schema_version": 3,
  "pack": {
    "pack_id": "my_pack_2026",
    "pack_name": "我的题库",
    "author": "你的名字",
    "created_at": "2026-11-09"
  },
  "questions": [
    {
      "id": "q_single_1",
      "course": "内科学",
      "type": "single_choice",
      "stem": "题干：单选题示例",
      "chapter": "第三章 冠心病",
      "lesson_index": 5,
      "options": ["选项A", "选项B", "选项C"],
      "answer": "选项A",
      "option_explanations": {
        "选项A": "为什么 A 对",
        "选项B": "为什么 B 错",
        "选项C": "为什么 C 错"
      },
      "overall_explanation": "整体解释：这道题考的是……（讲知识链/易混点，可省略）",
      "terms": {
        "名词A": "这个名词的准确定义（可查的词条，不是提示）",
        "名词B": "同上"
      },
      "principle": "系统性的原理解释：机制、因果链、临床意义（一到三段，可省略）",
      "tip": "记忆点（可省略）",
      "tags": ["示例标签"],
      "difficulty": 2
    },
    {
      "id": "q_multi_1",
      "course": "内科学",
      "type": "multiple_choice",
      "stem": "题干：多选题示例",
      "options": ["选项A", "选项B", "选项C", "选项D"],
      "answer": ["选项A", "选项C"],
      "option_explanations": {
        "选项A": "正确项之一",
        "选项B": "干扰项",
        "选项C": "正确项之一",
        "选项D": "干扰项"
      },
      "tip": "多选题要写多个正确项",
      "tags": ["示例标签"],
      "difficulty": 3
    },
    {
      "id": "q_card_1",
      "course": "诊断学",
      "type": "knowledge_card",
      "stem": "知识卡标题（一句话）",
      "content": "知识卡正文：把要记的内容写清楚。知识卡不用选项、不用答案、不判分。",
      "tip": "记忆点",
      "tags": ["示例标签"]
    }
  ]
}
    """.trimIndent()
}
