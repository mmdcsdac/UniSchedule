package com.unischedule.ui.review

import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.unischedule.R
import com.unischedule.databinding.ItemReviewExplanationBinding
import com.unischedule.databinding.ItemReviewOptionMultiBinding
import com.unischedule.databinding.ItemReviewOptionSingleBinding
import com.unischedule.databinding.ItemReviewPageBinding
import com.unischedule.review.markdown.LiteMarkdown
import com.unischedule.review.model.AnswerGrader
import com.unischedule.review.model.CardKind
import com.unischedule.review.model.GradeResult
import com.unischedule.review.model.QuestionContent
import com.unischedule.review.model.QuestionType
import com.unischedule.review.model.ReviewSessionItem

/**
 * 一页一道题的 ViewPager2 适配器（App 内与锁屏增强路径共用）。
 *
 * ## 为什么每页状态单独存
 *
 * ViewPager2 会回收页面：滑到第 5 题时第 1 题的 View 可能已经被复用。
 * 若把「选了哪几项 / 是否已提交」存在 View 上，往回滑就会丢。
 * 所以状态放在 [states] 里（与 item 一一对应），`onBindViewHolder` 每次重建。
 *
 * ## 判分的唯一通路
 *
 * 用户点的是**展示位置**，判分要的是**选项原文**。转换只在
 * [ReviewSessionItem.shuffled] 上做一次（`selectionsToOriginal`），
 * 之后 [AnswerGrader] 完全不知道洗牌这回事 —— 这样洗牌写错了也不会连带判分写错。
 */
class ReviewPageAdapter(
    private val items: List<ReviewSessionItem>,
    private val mode: Mode,
    private val callbacks: Callbacks
) : RecyclerView.Adapter<ReviewPageAdapter.PageHolder>() {

    enum class Mode {
        /** App 内：完整解析，可折叠 */
        IN_APP,

        /** 锁屏增强路径：只写回记录，不展开长篇逐项解析 */
        LOCK
    }

    interface Callbacks {
        /**
         * 用户提交了一页。
         * @param selectedOriginal 已换算回原始选项原文的选择
         */
        fun onAnswered(
            position: Int,
            item: ReviewSessionItem,
            correct: Boolean,
            selectedOriginal: List<String>,
            grade: GradeResult
        )

        /** 题后点「查看讲义」：宿主负责查关联资料并跳整页阅读；返回时作答现场不丢 */
        fun onOpenLecture(position: Int, item: ReviewSessionItem) {}

        /** 题后点「查看原文答案」：宿主查原题答案并弹窗，AI 答案会标注来源 */
        fun onOpenOriginalAnswer(position: Int, item: ReviewSessionItem) {}
    }

    /** 单页的作答状态 */
    class PageState {
        /** 用户勾选的**展示位置** */
        val selected = linkedSetOf<Int>()
        var submitted: Boolean = false
        var grade: GradeResult? = null
        /** 解析区是否显示全部选项（默认只显示有问题的那几项） */
        var showAll: Boolean = false
        /** 知识卡是否已点「验证答案」：在此之前正文/记忆点都藏着 */
        var verified: Boolean = false
    }

    val states: Array<PageState> = Array(items.size) { PageState() }

    val answeredCount: Int get() = states.count { it.submitted }
    val correctCount: Int get() = states.count { it.grade?.correct == true }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
        val binding = ItemReviewPageBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return PageHolder(binding)
    }

    override fun onBindViewHolder(holder: PageHolder, position: Int) {
        holder.bind(items[position], position, states[position])
    }

    inner class PageHolder(private val binding: ItemReviewPageBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ReviewSessionItem, position: Int, state: PageState) {
            val context = binding.root.context

            // ---- 题型标签 + 题干 ----
            binding.tvTypeLabel.text = when (item.type) {
                QuestionType.CARD -> item.type.label
                QuestionType.MULTIPLE ->
                    item.type.label + " · " + context.getString(R.string.review_multi_hint)
                else -> item.type.label
            }
            // 题干与知识卡正文都过一遍公式渲染：题库里大量 $d$ / $S_n$ 写法，
            // 直接展示会让用户看到原始 LaTeX，跟资料页不一致。
            // 知识卡验证前显示的是填空题干（记忆类挖空名词），不是原文。
            val prompt = if (item.isCard) item.cardPresentation.prompt else item.question.stem
            binding.tvStem.text = LiteMarkdown.render(prompt)

            // ---- 知识卡：验证前藏正文，验证后按类型显示解析 / 完整原文 ----
            binding.tvCardAnswerLabel.visibility = View.GONE
            if (item.isCard && state.verified) {
                val kind = item.cardPresentation.kind
                binding.tvCardAnswerLabel.visibility = View.VISIBLE
                binding.tvCardAnswerLabel.text = context.getString(
                    if (kind == CardKind.CALC)
                        R.string.review_card_answer_calc else R.string.review_card_answer_memory
                )
                binding.tvCardContent.visibility = View.VISIBLE
                binding.tvCardContent.text = LiteMarkdown.render(item.cardPresentation.answer)
            } else {
                binding.tvCardContent.visibility = View.GONE
            }

            // ---- 记忆点 ----
            // 选择题：作答前不显示（常把答案说破）；
            // 知识卡：验证答案之后才显示，避免提前剧透。
            val tip = item.question.tip
            val showTip = !tip.isNullOrBlank() &&
                (state.submitted || (item.isCard && state.verified))
            if (showTip) {
                binding.tvTip.visibility = View.VISIBLE
                binding.tvTip.text = LiteMarkdown.render(tip ?: "")
            } else {
                binding.tvTip.visibility = View.GONE
            }

            // ---- 选项 / 知识卡自评按钮 ----
            binding.optionsContainer.removeAllViews()
            binding.btnVerifyAnswer.visibility = View.GONE
            if (item.isCard) {
                binding.optionsContainer.visibility = View.GONE
                binding.btnSubmit.visibility = View.GONE
                if (!state.verified) {
                    // 第一步：先自己算 / 先回忆，点验证才展开答案
                    binding.btnVerifyAnswer.visibility = View.VISIBLE
                    binding.btnVerifyAnswer.setOnClickListener {
                        state.verified = true
                        notifyItemChanged(position)
                    }
                    binding.cardActions.visibility = View.GONE
                } else {
                    binding.btnVerifyAnswer.visibility = View.GONE
                    binding.cardActions.visibility =
                        if (state.submitted) View.GONE else View.VISIBLE
                    val isCalc = item.cardPresentation.kind == CardKind.CALC
                    binding.btnCardKnown.setText(
                        if (isCalc) R.string.review_card_calc_known else R.string.review_card_known
                    )
                    binding.btnCardUnknown.setText(
                        if (isCalc) R.string.review_card_calc_unknown else R.string.review_card_unknown
                    )
                    binding.btnCardKnown.setOnClickListener { submitCard(position, correct = true) }
                    binding.btnCardUnknown.setOnClickListener { submitCard(position, correct = false) }
                }
            } else {
                binding.optionsContainer.visibility = View.VISIBLE
                binding.cardActions.visibility = View.GONE
                buildOptions(item, state, position)
                binding.btnSubmit.visibility = if (state.submitted) View.GONE else View.VISIBLE
                binding.btnSubmit.isEnabled = state.selected.isNotEmpty()
                binding.btnSubmit.setOnClickListener { submit(position) }
            }

            // ---- 解析区 ----
            renderExplanation(item, state, position)

            // ---- 题后跳讲义：提交后才出现，避免作答前剧透 ----
            binding.btnOpenLecture.visibility =
                if (state.submitted && mode == Mode.IN_APP) View.VISIBLE else View.GONE
            binding.btnOpenLecture.setOnClickListener {
                callbacks.onOpenLecture(position, item)
            }
            binding.btnOriginalAnswer.visibility =
                if (state.submitted && mode == Mode.IN_APP) View.VISIBLE else View.GONE
            binding.btnOriginalAnswer.setOnClickListener {
                callbacks.onOpenOriginalAnswer(position, item)
            }
        }

        /** 重建选项行（单选 RadioButton 形态 / 多选 CheckBox 形态） */
        private fun buildOptions(item: ReviewSessionItem, state: PageState, position: Int) {
            val container = binding.optionsContainer
            val inflater = LayoutInflater.from(container.context)
            val isSingle = item.type == QuestionType.SINGLE

            item.presentedOptions.forEachIndexed { index, text ->
                if (isSingle) {
                    val optionBinding =
                        ItemReviewOptionSingleBinding.inflate(inflater, container, false)
                    optionBinding.tvOption.text = text
                    optionBinding.rbOption.isChecked = index in state.selected
                    styleOption(optionBinding.optionCard, optionBinding.tvOption, item, state, index)
                    optionBinding.optionCard.setOnClickListener {
                        if (state.submitted) return@setOnClickListener
                        // 单选：点谁就只选谁
                        state.selected.clear()
                        state.selected += index
                        notifyItemChanged(position)
                    }
                    container.addView(optionBinding.root)
                } else {
                    val optionBinding =
                        ItemReviewOptionMultiBinding.inflate(inflater, container, false)
                    optionBinding.tvOption.text = text
                    optionBinding.cbOption.isChecked = index in state.selected
                    styleOption(optionBinding.optionCard, optionBinding.tvOption, item, state, index)
                    optionBinding.optionCard.setOnClickListener {
                        if (state.submitted) return@setOnClickListener
                        if (!state.selected.remove(index)) state.selected += index
                        notifyItemChanged(position)
                    }
                    container.addView(optionBinding.root)
                }
            }
        }

        /**
         * 提交后给选项卡片上色：
         * 正确项绿、用户选错的项红、其它中性。
         * 提交前统一细描边（选中态由 RadioButton/CheckBox 自己表达）。
         */
        private fun styleOption(
            card: MaterialCardView,
            textView: TextView,
            item: ReviewSessionItem,
            state: PageState,
            index: Int
        ) {
            val context = card.context
            val neutralLine = ContextCompat.getColor(context, R.color.brand_outline)
            val neutralText = resolveColor(
                card, com.google.android.material.R.attr.colorOnSurface, Color.BLACK
            )
            val density = card.resources.displayMetrics.density

            if (!state.submitted) {
                card.strokeColor = neutralLine
                card.strokeWidth = density.toInt()
                textView.setTextColor(neutralText)
                return
            }

            val option = item.presentedOptions[index]
            val isCorrect = option in item.correctAnswers
            val isSelected = index in state.selected

            val (stroke, textColor) = when {
                isCorrect -> ContextCompat.getColor(context, R.color.review_correct) to
                    ContextCompat.getColor(context, R.color.review_correct)

                isSelected -> ContextCompat.getColor(context, R.color.review_wrong) to
                    ContextCompat.getColor(context, R.color.review_wrong)

                else -> neutralLine to neutralText
            }
            card.strokeColor = stroke
            card.strokeWidth = (2 * density).toInt()
            textView.setTextColor(textColor)
        }

        /** 结果 + 逐项解析 */
        private fun renderExplanation(item: ReviewSessionItem, state: PageState, position: Int) {
            val grade = state.grade
            if (!state.submitted || grade == null) {
                binding.explanationBlock.visibility = View.GONE
                return
            }

            binding.explanationBlock.visibility = View.VISIBLE
            val context = binding.root.context
            val correctColor = ContextCompat.getColor(context, R.color.review_correct)
            val wrongColor = ContextCompat.getColor(context, R.color.review_wrong)

            val title = SpannableStringBuilder()
            title.append(
                if (item.isCard) {
                    // 知识卡是用户自评，结论用他刚才点的那个词，别硬套「回答正确/错误」
                    val isCalc = item.cardPresentation.kind == CardKind.CALC
                    context.getString(
                        when {
                            grade.correct && isCalc -> R.string.review_card_calc_known
                            grade.correct -> R.string.review_card_known
                            isCalc -> R.string.review_card_calc_unknown
                            else -> R.string.review_card_unknown
                        }
                    )
                } else {
                    when {
                        grade.correct -> context.getString(R.string.review_result_correct)
                        grade.partiallyCorrect -> context.getString(R.string.review_result_partial)
                        else -> context.getString(R.string.review_result_wrong)
                    }
                }
            )
            title.setSpan(
                ForegroundColorSpan(if (grade.correct) correctColor else wrongColor),
                0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            if (!item.isCard && !grade.correct) {
                // 单选没有「漏选/多选」这回事：只有一个答案，
                // 要么对要么错，错了直接给正确答案。
                if (item.type == QuestionType.SINGLE) {
                    title.append("\n")
                    title.append(
                        context.getString(
                            R.string.review_result_answer,
                            item.correctAnswers.joinToString("、")
                        )
                    )
                } else {
                    if (grade.missed.isNotEmpty()) {
                        title.append("\n")
                        title.append(
                            context.getString(
                                R.string.review_result_missed,
                                grade.missed.joinToString("、")
                            )
                        )
                    }
                    if (grade.selectedWrong.isNotEmpty()) {
                        title.append("\n")
                        title.append(
                            context.getString(
                                R.string.review_result_extra,
                                grade.selectedWrong.joinToString("、")
                            )
                        )
                    }
                }
            }
            binding.tvResult.text = title

            // 知识卡没有逐项解析，只给结论 + 记忆点
            if (item.isCard) {
                binding.tvToggle.visibility = View.GONE
                binding.explanationList.removeAllViews()
                return
            }

            // 锁屏模式也给完整解析（逐项 + 整体）：用户答完题最想知道的
            // 就是「为什么错」，锁屏上不给解析等于白做一道。
            binding.tvToggle.visibility = View.VISIBLE
            binding.tvToggle.text = context.getString(
                if (state.showAll) R.string.review_collapse else R.string.review_expand
            )
            binding.resultHeader.setOnClickListener {
                state.showAll = !state.showAll
                notifyItemChanged(position)
            }

            binding.explanationList.removeAllViews()
            val inflater = LayoutInflater.from(context)

            item.presentedOptions.forEachIndexed { index, option ->
                val isCorrect = option in item.correctAnswers
                val isSelected = index in state.selected
                val problematic = (isSelected && !isCorrect) || (isCorrect && !isSelected)
                // 默认只看到出问题的那几项；点「展开全部」才看完整清单
                if (!state.showAll && !problematic) return@forEachIndexed

                val rowBinding = ItemReviewExplanationBinding.inflate(
                    inflater, binding.explanationList, false
                )
                val (statusColor, prefix) = when {
                    isCorrect && isSelected -> correctColor to "✓ "
                    isCorrect -> correctColor to "✓ 漏选 "
                    isSelected -> wrongColor to "✗ 多选 "
                    else -> ContextCompat.getColor(context, R.color.review_neutral) to "· "
                }
                rowBinding.statusBar.setBackgroundColor(statusColor)
                rowBinding.tvOptionText.text = buildString {
                    append(prefix)
                    append(option)
                }
                rowBinding.tvOptionText.setTextColor(statusColor)

                val explanation = item.explanationAt(index)
                if (explanation.isBlank()) {
                    rowBinding.tvExplanation.visibility = View.GONE
                } else {
                    rowBinding.tvExplanation.visibility = View.VISIBLE
                    rowBinding.tvExplanation.text = LiteMarkdown.render(explanation)
                }
                binding.explanationList.addView(rowBinding.root)
            }

            if (binding.explanationList.childCount == 0) {
                val empty = TextView(context)
                empty.text = context.getString(R.string.review_explanation_empty)
                empty.setTextColor(ContextCompat.getColor(context, R.color.brand_on_surface_variant))
                binding.explanationList.addView(empty)
            }

            // 整题的整体解释（可选）：讲知识链/易混点，和逐项解析互补
            val overall = item.question.overallExplanation
            if (!overall.isNullOrBlank()) {
                binding.explanationList.addView(buildExplanationText(
                    context.getString(R.string.review_overall_explanation, overall)
                ))
            }

            // 总解析 · 名词解释（可查词条）
            val terms = QuestionContent.terms(item.question)
            if (terms.isNotEmpty()) {
                val body = buildString {
                    append(context.getString(R.string.review_terms_title))
                    terms.forEach { (term, definition) ->
                        append("\n· ")
                        append(term)
                        append("：")
                        append(definition)
                    }
                }
                binding.explanationList.addView(buildExplanationText(body))
            }

            // 总解析 · 系统性原理
            val principle = item.question.principle
            if (!principle.isNullOrBlank()) {
                binding.explanationList.addView(
                    buildExplanationText(
                        context.getString(R.string.review_principle_title, principle)
                    )
                )
            }
        }

        /** 解析区里的一段说明文字（统一字号与间距） */
        private fun buildExplanationText(text: String): TextView {
            val view = TextView(binding.root.context)
            view.text = LiteMarkdown.render(text)
            view.textSize = 13f
            view.setTextColor(
                resolveColor(
                    binding.root,
                    com.google.android.material.R.attr.colorOnSurface,
                    Color.WHITE
                )
            )
            val pad = (8 * binding.root.resources.displayMetrics.density).toInt()
            view.setPadding(0, pad, 0, 0)
            return view
        }

        private fun submit(position: Int) {
            val item = items[position]
            val state = states[position]
            if (state.submitted) return
            if (state.selected.isEmpty()) {
                Toast.makeText(
                    binding.root.context, R.string.review_select_first, Toast.LENGTH_SHORT
                ).show()
                return
            }

            // 展示位置 → 原始选项原文（唯一的换算点）
            val selectedOriginal = item.shuffled
                ?.selectionsToOriginal(state.selected)
                ?: state.selected.mapNotNull { item.originalOptions.getOrNull(it) }

            val grade = AnswerGrader.grade(item.type, item.correctAnswers, selectedOriginal)
            state.submitted = true
            state.grade = grade
            state.showAll = grade.correct

            notifyItemChanged(position)
            callbacks.onAnswered(position, item, grade.correct, selectedOriginal, grade)
        }

        private fun submitCard(position: Int, correct: Boolean) {
            val item = items[position]
            val state = states[position]
            if (state.submitted) return

            val grade = GradeResult(
                correct = correct,
                correctOptions = emptyList(),
                selectedCorrect = emptyList(),
                selectedWrong = emptyList(),
                missed = emptyList()
            )
            state.submitted = true
            state.grade = grade
            state.showAll = true

            notifyItemChanged(position)
            callbacks.onAnswered(position, item, correct, emptyList(), grade)
        }

        private fun resolveColor(view: View, attr: Int, fallback: Int): Int {
            val typed = view.context.obtainStyledAttributes(intArrayOf(attr))
            return try {
                typed.getColor(0, fallback)
            } finally {
                typed.recycle()
            }
        }
    }
}
