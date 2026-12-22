package com.unischedule.ui.todo

import android.app.TimePickerDialog
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.unischedule.R
import com.unischedule.data.todo.FreeTimeConfig
import com.unischedule.data.todo.FreeTimeConfigStore
import com.unischedule.data.todo.TodoReminderScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime

/**
 * 空闲提醒规则设置。
 *
 * 四个参数以前写死在 [com.unischedule.data.todo.FreeTimeFinder]（空闲时段查找器）里，现在可改：
 * 提醒时段起止、最小空闲时长、向后搜索天数。保存后立即强制重排全部待办闹钟。
 */
class FreeTimeSettingsActivity : AppCompatActivity() {

    private lateinit var store: FreeTimeConfigStore
    private var dayStart: LocalTime = FreeTimeConfig.DEFAULT_DAY_START
    private var dayEnd: LocalTime = FreeTimeConfig.DEFAULT_DAY_END

    private lateinit var startButton: TextView
    private lateinit var endButton: TextView
    private lateinit var minGapInput: TextInputEditText
    private lateinit var daysInput: TextInputEditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.unischedule.ui.theme.ThemeApplier.apply(this)
        title = getString(R.string.free_time_settings_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        store = FreeTimeConfigStore(this)
        val initial = store.load()
        dayStart = initial.dayStart
        dayEnd = initial.dayEnd

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }
        root.addView(label(getString(R.string.free_time_settings_desc)))

        root.addView(label(getString(R.string.free_time_day_start)))
        startButton = timeButton(dayStart) { picked ->
            dayStart = picked
            render()
        }
        root.addView(startButton)

        root.addView(label(getString(R.string.free_time_day_end)))
        endButton = timeButton(dayEnd) { picked ->
            dayEnd = picked
            render()
        }
        root.addView(endButton)

        root.addView(label(getString(R.string.free_time_min_gap)))
        minGapInput = TextInputEditText(this).apply {
            setText(initial.minFreeMinutes.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        root.addView(TextInputLayout(this).apply { addView(minGapInput) })

        root.addView(label(getString(R.string.free_time_days_ahead)))
        daysInput = TextInputEditText(this).apply {
            setText(initial.maxDaysAhead.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        root.addView(TextInputLayout(this).apply { addView(daysInput) })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        val reset = TextView(this).apply {
            text = getString(R.string.free_time_reset)
            textSize = 14f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setOnClickListener {
                val def = FreeTimeConfig.DEFAULT
                dayStart = def.dayStart
                dayEnd = def.dayEnd
                minGapInput.setText(def.minFreeMinutes.toString())
                daysInput.setText(def.maxDaysAhead.toString())
                render()
            }
        }
        val save = TextView(this).apply {
            text = getString(R.string.free_time_save)
            textSize = 14f
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setTextColor(android.graphics.Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(resolveAttr(com.google.android.material.R.attr.colorPrimary))
            }
            setOnClickListener { save() }
        }
        actions.addView(reset, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(save, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.6f)
            .apply { marginStart = dp(8) })
        root.addView(actions)

        setContentView(root)
        render()
    }

    private fun timeButton(initial: LocalTime, onPicked: (LocalTime) -> Unit): TextView =
        TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(8), 0, dp(8))
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorPrimary))
            setOnClickListener {
                TimePickerDialog(
                    this@FreeTimeSettingsActivity,
                    { _, hour, minute -> onPicked(LocalTime.of(hour, minute)) },
                    initial.hour, initial.minute, true
                ).show()
            }
        }

    private fun render() {
        startButton.text = String.format("%02d:%02d", dayStart.hour, dayStart.minute)
        endButton.text = String.format("%02d:%02d", dayEnd.hour, dayEnd.minute)
    }

    private fun save() {
        val minGap = minGapInput.text?.toString()?.trim()?.toLongOrNull()
            ?: FreeTimeConfig.DEFAULT_MIN_FREE_MINUTES
        val days = daysInput.text?.toString()?.trim()?.toIntOrNull()
            ?: FreeTimeConfig.DEFAULT_MAX_DAYS_AHEAD
        val config = FreeTimeConfig.sanitize(dayStart, dayEnd, minGap, days)
        store.save(config)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                TodoReminderScheduler.reschedule(applicationContext, forceRebuild = true)
            }
            Toast.makeText(this@FreeTimeSettingsActivity, R.string.free_time_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        setPadding(0, dp(12), 0, dp(2))
        setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) tv.data else 0xFF1A1C1E.toInt()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
