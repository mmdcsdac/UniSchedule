package com.unischedule.widget

import android.os.Bundle
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.databinding.ActivityQuickAddTodoBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 待办组件「+」打开的极简快速添加面板。
 *
 * 标准桌面组件（RemoteViews）不允许在组件内部嵌 EditText，
 * 所以用一个浮层输入条承接：自动聚焦、回车即存、存完立刻关，
 * 比进 App 再点新建少两步。
 */
class QuickAddTodoActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQuickAddTodoBinding
    private var category: String = TodoCategory.HOMEWORK

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityQuickAddTodoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setFinishOnTouchOutside(true)

        renderCategories()
        binding.inputQuickTodoTitle.requestFocus()

        binding.inputQuickTodoTitle.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                save()
                true
            } else {
                false
            }
        }
        binding.btnQuickTodoSave.setOnClickListener { save() }
        binding.btnQuickTodoCancel.setOnClickListener { finish() }
    }

    private fun renderCategories() {
        val container = binding.rowQuickTodoCategories
        container.removeAllViews()
        TodoCategory.ALL.forEach { name ->
            val chip = LayoutInflater.from(this)
                .inflate(R.layout.widget_quick_category_chip, container, false) as TextView
            chip.text = name
            chip.isSelected = name == category
            chip.setBackgroundResource(
                if (name == category) R.drawable.widget_quick_chip_on
                else R.drawable.widget_quick_chip_off
            )
            chip.setOnClickListener {
                category = name
                renderCategories()
            }
            container.addView(chip)
        }
    }

    private fun save() {
        val title = binding.inputQuickTodoTitle.text?.toString()?.trim().orEmpty()
        if (title.isEmpty()) {
            binding.inputQuickTodoTitle.error = getString(R.string.widget_todo_quick_empty)
            return
        }
        binding.btnQuickTodoSave.isEnabled = false
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                (application as UniScheduleApp).database.todoDao()
                    .insert(Todo(title = title, category = category))
                TodoWidget.refreshAll(this@QuickAddTodoActivity)
            }
            finish()
        }
    }
}
