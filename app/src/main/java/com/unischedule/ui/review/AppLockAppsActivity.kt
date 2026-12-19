package com.unischedule.ui.review

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.unischedule.R
import com.unischedule.databinding.ActivityAppLockBinding
import com.unischedule.databinding.ItemAppLockBinding
import com.unischedule.review.lock.AppLockSettings
import com.unischedule.review.lock.UsageAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 应用锁：勾选「打开前要先复习」的应用。
 *
 * 只列出**有桌面图标的应用**（`CATEGORY_LAUNCHER`）—— 系统组件、输入法、
 * 后台服务勾了也没意义，还会让列表长得没法找。
 */
class AppLockAppsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAppLockBinding
    private val settings by lazy { AppLockSettings(this) }
    private val adapter = AppAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppLockBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                adapter.filter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        loadApps()
    }

    private fun loadApps() {
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) { listLaunchableApps() }
            val usage = withContext(Dispatchers.IO) {
                runCatching { UsageAccess.todayUsageByPackage(this@AppLockAppsActivity) }
                    .getOrDefault(emptyMap())
            }
            adapter.submit(apps, settings.lockedPackages, usage)
            binding.tvCount.text = getString(R.string.app_lock_count, settings.lockedPackages.size)
            binding.tvEmpty.visibility = if (apps.isEmpty()) ViewGroup.VISIBLE else ViewGroup.GONE
        }
    }

    private data class AppEntry(
        val packageName: String,
        val label: String,
        val icon: android.graphics.drawable.Drawable
    )

    /**
     * 列出可锁的应用。
     *
     * 三类都要查，否则会「应用不全」：
     *  1. `CATEGORY_LAUNCHER`：普通应用（微信、B 站…）
     *  2. `CATEGORY_LEANBACK_LAUNCHER`：TV/车机风格的应用
     *  3. 用 `getInstalledApplications` 补漏：有些系统应用（设置、相册、应用商店）
     *     没有标准 launcher intent，但仍可从桌面/下拉栏启动
     *
     * 三者都按包名去重；本应用自己排除（锁自己没有意义）。
     */
    private fun listLaunchableApps(): List<AppEntry> {
        val pm = packageManager
        val seen = HashSet<String>()
        val result = mutableListOf<AppEntry>()

        fun add(appInfo: ApplicationInfo) {
            val pkg = appInfo.packageName
            if (pkg == packageName) return
            if (!seen.add(pkg)) return
            result += AppEntry(
                packageName = pkg,
                label = pm.getApplicationLabel(appInfo).toString(),
                icon = pm.getApplicationIcon(appInfo)
            )
        }

        val queryFlags = PackageManager.MATCH_ALL or
            PackageManager.MATCH_DISABLED_COMPONENTS

        listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        ).forEach { intent ->
            runCatching { pm.queryIntentActivities(intent, queryFlags) }.getOrDefault(emptyList())
                .forEach { info -> runCatching { add(info.activityInfo.applicationInfo) } }
        }

        // 补漏：没有标准 launcher 的系统应用（可见性受 <queries> 约束，能看到的就列）
        runCatching {
            pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
        }.getOrDefault(emptyList()).forEach { appInfo ->
            val hasLaunchIntent = runCatching { pm.getLaunchIntentForPackage(appInfo.packageName) }
                .getOrNull() != null
            val isSystemUi = appInfo.packageName == "com.android.systemui"
            if (hasLaunchIntent || (!isSystemUi && appInfo.packageName.startsWith("com.android."))) {
                runCatching { add(appInfo) }
            }
        }

        return result.sortedBy { it.label.lowercase() }
    }

    private inner class AppAdapter : RecyclerView.Adapter<AppAdapter.Holder>() {

        private val all = mutableListOf<AppEntry>()
        private val shown = mutableListOf<AppEntry>()
        private var locked: Set<String> = emptySet()
        private var usage: Map<String, Long> = emptyMap()

        fun submit(
            apps: List<AppEntry>,
            lockedPackages: Set<String>,
            usageByPackage: Map<String, Long>
        ) {
            all.clear(); all += apps
            shown.clear(); shown += apps
            locked = lockedPackages
            usage = usageByPackage
            notifyDataSetChanged()
        }

        fun filter(query: String) {
            val q = query.trim()
            shown.clear()
            shown += if (q.isEmpty()) all else all.filter {
                it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
            }
            notifyDataSetChanged()
            binding.tvEmpty.visibility =
                if (shown.isEmpty()) ViewGroup.VISIBLE else ViewGroup.GONE
        }

        inner class Holder(val itemBinding: ItemAppLockBinding) :
            RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemAppLockBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = shown.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = shown[position]
            holder.itemBinding.ivIcon.setImageDrawable(entry.icon)
            holder.itemBinding.tvLabel.text = entry.label

            // 今天用了多久（需要「使用情况访问」；没授权就不显示）
            val usedMs = usage[entry.packageName]
            if (usedMs != null && usedMs > 0) {
                holder.itemBinding.tvUsage.visibility = ViewGroup.VISIBLE
                holder.itemBinding.tvUsage.text = holder.itemBinding.root.context.getString(
                    R.string.app_lock_today_usage,
                    UsageAccess.formatDuration(usedMs)
                )
            } else {
                holder.itemBinding.tvUsage.visibility = ViewGroup.GONE
            }

            // 先摘掉监听，避免绑定期间触发写盘
            holder.itemBinding.cbLocked.setOnCheckedChangeListener(null)
            holder.itemBinding.cbLocked.isChecked = entry.packageName in locked
            holder.itemBinding.cbLocked.setOnCheckedChangeListener { _, checked ->
                locked = if (checked) locked + entry.packageName
                else locked - entry.packageName
                settings.lockedPackages = locked
                binding.tvCount.text = getString(R.string.app_lock_count, locked.size)
            }
        }
    }
}
