package com.unischedule.ui.theme

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.unischedule.R
import com.unischedule.databinding.ActivityThemeSettingsBinding

/**
 * 外观与配色设置。
 *
 * 上：预设色板（8 个可点色块，当前项打勾）
 * 下：自定义 —— 打开 HSV 取色器，取到的颜色直接生效
 * 底部：实时预览（工具栏色条 + 两个示例控件）
 *
 * 选完立即保存并 [recreate] —— 让本页自身也换上新色，
 * 用户能马上看到效果，不用退出去再进来。
 */
class ThemeSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityThemeSettingsBinding
    private lateinit var store: ThemeStore

    private lateinit var presetRow: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityThemeSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        store = ThemeStore(this)

        ThemeApplier.apply(this)
        presetRow = binding.presetRow
        binding.btnCustom.setOnClickListener { pickCustom() }

        renderPresets()
        renderPreview()
        setupBackground()
        setupLines()
    }

    // ---------------- 表头 / 分割线颜色 ----------------

    private fun setupLines() {
        binding.btnHeaderColor.setOnClickListener {
            ColorPickerDialog.show(
                this, bgStore.headerColor ?: resolveAttr(com.google.android.material.R.attr.colorSurface)
            ) { picked ->
                bgStore.headerColor = picked
                renderLines()
            }
        }
        binding.headerColorSwatch.setOnClickListener { binding.btnHeaderColor.performClick() }
        binding.btnHeaderColorReset.setOnClickListener {
            bgStore.headerColor = null
            renderLines()
        }

        binding.btnGridColor.setOnClickListener {
            ColorPickerDialog.show(
                this, bgStore.gridLineColor ?: resolveAttr(com.google.android.material.R.attr.colorOutline)
            ) { picked ->
                bgStore.gridLineColor = picked
                renderLines()
            }
        }
        binding.gridColorSwatch.setOnClickListener { binding.btnGridColor.performClick() }
        binding.btnGridColorReset.setOnClickListener {
            bgStore.gridLineColor = null
            renderLines()
        }

        renderLines()
    }

    private fun renderLines() {
        binding.headerColorSwatch.background = swatch(bgStore.headerColor ?: 0x00000000)
        binding.gridColorSwatch.background = swatch(bgStore.gridLineColor ?: 0x00000000)
        binding.btnHeaderColorReset.isEnabled = bgStore.headerColor != null
        binding.btnGridColorReset.isEnabled = bgStore.gridLineColor != null
    }

    /** 色块：没设过时显示成斜线占位（表示「跟随主题」），设过就显示实色 */
    private fun swatch(color: Int) = android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = dp(8).toFloat()
        if (color == 0) {
            setColor(resolveAttr(com.google.android.material.R.attr.colorSurface))
            setStroke(dp(1), resolveAttr(com.google.android.material.R.attr.colorOutline))
        } else {
            setColor(color)
            setStroke(dp(1), resolveAttr(com.google.android.material.R.attr.colorOutline))
        }
    }

    // ---------------- 课表背景 ----------------

    private lateinit var bgStore: com.unischedule.ui.timetable.TimetableBackgroundStore

    private val pickImage = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            // 拿持久读权限：否则重启后图片就读不到了
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            bgStore.imageUri = uri.toString()
            bgStore.mode = com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.IMAGE
            com.unischedule.ui.timetable.TimetableBackgroundPainter.invalidate()
            renderBackground()
        }
    }

    private fun setupBackground() {
        bgStore = com.unischedule.ui.timetable.TimetableBackgroundStore(this)

        binding.bgModeGroup.setOnCheckedChangeListener { _, checkedId ->
            bgStore.mode = when (checkedId) {
                R.id.bgModeSolid -> com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.SOLID
                R.id.bgModeImage -> com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.IMAGE
                else -> com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.THEME
            }
            renderBackground()
        }

        binding.btnBgColor.setOnClickListener {
            ColorPickerDialog.show(this, bgStore.solidColor ?: 0xFFF5F6FA.toInt()) { picked ->
                bgStore.solidColor = picked
                bgStore.mode = com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.SOLID
                binding.bgModeSolid.isChecked = true
                renderBackground()
            }
        }
        binding.bgColorSwatch.setOnClickListener { binding.btnBgColor.performClick() }

        binding.btnBgImage.setOnClickListener { pickImage.launch("image/*") }
        binding.btnBgImageClear.setOnClickListener {
            bgStore.imageUri = null
            com.unischedule.ui.timetable.TimetableBackgroundPainter.invalidate()
            if (bgStore.mode == com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.IMAGE) {
                bgStore.mode = com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.THEME
            }
            renderBackground()
        }
    }

    private fun renderBackground() {
        binding.bgModeGroup.check(
            when (bgStore.mode) {
                com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.SOLID -> R.id.bgModeSolid
                com.unischedule.ui.timetable.TimetableBackgroundStore.Mode.IMAGE -> R.id.bgModeImage
                else -> R.id.bgModeTheme
            }
        )

        binding.bgColorSwatch.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(bgStore.solidColor ?: 0xFFF5F6FA.toInt())
            setStroke(dp(1), resolveAttr(com.google.android.material.R.attr.colorOutline))
        }

        val uri = bgStore.imageUri
        val exists = uri != null &&
            com.unischedule.ui.timetable.TimetableBackgroundPainter.canRead(this, uri)
        binding.btnBgImageClear.visibility = if (uri != null) View.VISIBLE else View.GONE
        binding.tvBgImageName.text = when {
            uri == null -> getString(R.string.bg_image_none)
            !exists -> getString(R.string.bg_image_lost)
            else -> getString(
                R.string.bg_image_current,
                com.unischedule.ui.timetable.TimetableBackgroundPainter.displayName(this, uri)
                    ?: uri
            )
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ---------------- 预设色板 ----------------

    private fun renderPresets() {
        presetRow.removeAllViews()
        // 从未选过时按默认（BLUE）显示选中，否则用户看不出「当前是哪个」
        val current = store.preset ?: ThemePreset.BLUE.takeIf { store.customColor == null }
        val dark = ThemeStore.isNight(this)

        ThemePreset.entries.forEach { preset ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener {
                    store.preset = preset
                    recreate() // 让本页也立刻换色
                }
            }

            val swatch = TextView(this).apply {
                text = if (preset == current) "✓" else ""
                gravity = Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                textSize = 18f
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(preset.accent(dark))
                    // 选中的圈一圈深色描边，一眼看出当前项
                    if (preset == current) {
                        setStroke(dp(3), resolveAttr(com.google.android.material.R.attr.colorOnSurface))
                    }
                }
            }
            cell.addView(swatch, LinearLayout.LayoutParams(dp(44), dp(44)))
            cell.addView(
                TextView(this).apply {
                    text = getString(preset.labelRes)
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            )

            presetRow.addView(
                cell,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
        }
    }

    // ---------------- 自定义 ----------------

    private fun pickCustom() {
        val initial = store.customColor ?: store.accent(this)
        ColorPickerDialog.show(this, initial) { picked ->
            store.customColor = picked
            recreate()
        }
    }

    // ---------------- 实时预览 ----------------

    private fun renderPreview() {
        val accent = store.accent(this)
        binding.previewBar.setBackgroundColor(accent)
        binding.btnPreviewFilled.backgroundTintList =
            android.content.res.ColorStateList.valueOf(accent)
        binding.tvCurrent.text = getString(
            R.string.theme_current,
            String.format("#%06X", 0xFFFFFF and accent)
        )
    }

    // ---------------- 工具 ----------------

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) tv.data else 0xFF1A1C1E.toInt()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
