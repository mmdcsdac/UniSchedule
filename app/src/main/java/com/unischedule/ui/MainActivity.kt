package com.unischedule.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.unischedule.R
import com.unischedule.databinding.ActivityMainBinding
import com.unischedule.ui.importwizard.ImportWizardActivity
import com.unischedule.ui.timetable.TimetableFragment

/**
 * 主界面：底部导航 + Fragment 容器。
 *
 * 四个 Tab：课表 / 待办 / 复习 / 设置。
 *  - 复习 Tab  → ReviewTabFragment（原网站 Tab 已替换）
 *  网站书签页（WebNavFragment）代码保留，但不再占用底部导航格位。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    /**
     * 每次回到前台都重新着色。
     *
     * 用户可能刚从「外观与配色」页改了主题色回来 —— 此时本 Activity
     * 没有重建（栈里还在），只在 onCreate 里着色会让工具栏保持旧色。
     * 遍历一遍视图树的开销可以忽略。
     */
    override fun onResume() {
        super.onResume()
        com.unischedule.ui.theme.ThemeApplier.apply(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 应用用户配色（工具栏/按钮/开关等着色）
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_timetable -> {
                    show(TAG_TIMETABLE)
                    setChromeVisible(true, R.string.title_timetable)
                    binding.fabImport.show()
                    true
                }
                R.id.nav_todo -> {
                    show(TAG_TODO)
                    setChromeVisible(true, R.string.title_todo)
                    binding.fabImport.hide()
                    true
                }
                R.id.nav_review -> {
                    show(TAG_REVIEW)
                    setChromeVisible(true, R.string.title_review)
                    binding.fabImport.hide()
                    true
                }
                R.id.nav_settings -> {
                    show(TAG_SETTINGS)
                    setChromeVisible(true, R.string.title_settings)
                    binding.fabImport.hide()
                    true
                }
                else -> false
            }
        }

        // Phase 3 的入口。此刻点进去是个能跑的占位页。
        binding.fabImport.setOnClickListener {
            startActivity(Intent(this, ImportWizardActivity::class.java))
        }

        // 只在首次创建时挂默认 Tab。
        // 屏幕旋转后 FragmentManager 会自动恢复上一个 Tab 的 Fragment，
        // 这里若再设一次 selectedItemId 会触发 show()，与恢复出来的状态打架。
        if (savedInstanceState == null) {
            // 桌面组件点击可直达对应标签页，默认仍是课表
            binding.bottomNav.selectedItemId = when (intent.getStringExtra(EXTRA_TAB)) {
                TAB_TODO -> R.id.nav_todo
                TAB_REVIEW -> R.id.nav_review
                TAB_SETTINGS -> R.id.nav_settings
                else -> R.id.nav_timetable
            }
            // 首次启动就把该要的权限要了 —— 别等用户配好课表才发现收不到提醒
            PermissionGate.onFirstLaunch(this)
        }
    }


    /**
     * 顶部标题栏的显示与标题切换。
     *
     * 一度试过在课表页隐藏它（省高度），但用户反馈还是要有标题栏 ——
     * 恢复成四个 Tab 都有标题栏。
     */
    private fun setChromeVisible(visible: Boolean, titleRes: Int? = null) {
        binding.appBar.visibility = if (visible) android.view.View.VISIBLE else android.view.View.GONE
        titleRes?.let { binding.toolbar.setTitle(it) }
    }

    /**
     * 切换 Tab。
     *
     * 用 show/hide 而非 replace：各 Tab 的滚动位置、RecyclerView 状态在来回切换时不丢，
     * 代价是内存里同时留着几个 Fragment（对课表这种量级完全可接受）。
     *
     * 注意 FragmentTransaction 的 setReorderingAllowed：
     * 不显式开启的话，hide/add 在同一个事务里逐个执行会先走一遍中间状态，
     * 在 Fragment 生命周期回调里做恢复操作时可能出现一闪而过的空白。
     */
    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean = when (item.itemId) {
        R.id.action_import -> {
            startActivity(Intent(this, ImportWizardActivity::class.java))
            true
        }
        R.id.menu_calendar_sync -> {
            startActivity(Intent(this, com.unischedule.ui.calendar.CalendarSyncActivity::class.java))
            true
        }
        R.id.menu_reminder -> {
            startActivity(Intent(this, com.unischedule.ui.reminder.ReminderSettingsActivity::class.java))
            true
        }
        R.id.menu_export -> {
            startActivity(Intent(this, com.unischedule.ui.export.ExportActivity::class.java))
            true
        }
        R.id.menu_review -> {
            startActivity(Intent(this, com.unischedule.ui.review.ReviewHomeActivity::class.java))
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun show(tag: String) {
        val fm = supportFragmentManager
        val tx = fm.beginTransaction().setReorderingAllowed(true)

        // 先藏起所有已添加的
        for (existing in fm.fragments) {
            tx.hide(existing)
        }

        val target = fm.findFragmentByTag(tag)
        if (target == null) {
            tx.add(R.id.fragmentContainer, createFragment(tag), tag)
        } else {
            tx.show(target)
        }

        tx.commit()
    }

    private fun createFragment(tag: String): Fragment = when (tag) {
        // Phase 4 起课表 Tab 换成真实周视图，数据由 Room Flow 驱动
        TAG_TIMETABLE -> TimetableFragment()
        // 待办事项
        TAG_TODO -> com.unischedule.ui.todo.TodoFragment()
        // 随手复习 Tab：统计看板 + 练习 / 题库包 / 学习资料（网站 Tab 已替换）
        TAG_REVIEW -> com.unischedule.ui.review.ReviewTabFragment()
        // 设置 Tab：功能入口 + 数据管理 + 关于
        else -> com.unischedule.ui.settings.SettingsFragment()
    }

    companion object {
        const val TAG_TIMETABLE = "tab_timetable"
        const val TAG_TODO = "tab_todo"
        const val TAG_REVIEW = "tab_review"
        const val TAG_SETTINGS = "tab_settings"

        /** 桌面组件点击直达标签页时用 */
        const val EXTRA_TAB = "extra_tab"
        const val TAB_TIMETABLE = "timetable"
        const val TAB_TODO = "todo"
        const val TAB_REVIEW = "review"
        const val TAB_SETTINGS = "settings"
    }
}
