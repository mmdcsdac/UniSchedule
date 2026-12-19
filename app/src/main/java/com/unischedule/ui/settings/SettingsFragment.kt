package com.unischedule.ui.settings

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.databinding.FragmentSettingsBinding
import com.unischedule.reminder.ReminderScheduler
import com.unischedule.ui.calendar.CalendarSyncActivity
import com.unischedule.ui.export.ExportActivity
import com.unischedule.ui.reminder.ReminderSettingsActivity
import kotlinx.coroutines.launch

/**
 * 设置页：各功能入口 + 数据管理 + 关于。
 *
 * 功能页的入口在主界面菜单里也有，这里再集中一份 ——
 * 设置页是用户「找不到功能时最后会翻的地方」，重复入口比缺入口好。
 * 用普通行布局而不是 PreferenceFragment：一共 5 行，
 * Preference 的读写机制在这里纯属负担。
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private val database by lazy { (requireActivity().application as UniScheduleApp).database }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.rowReminder.setOnClickListener {
            startActivity(Intent(requireContext(), ReminderSettingsActivity::class.java))
        }
        binding.rowReview.setOnClickListener {
            startActivity(
                Intent(requireContext(), com.unischedule.ui.review.ReviewHomeActivity::class.java)
            )
        }
        binding.rowCalendar.setOnClickListener {
            startActivity(Intent(requireContext(), CalendarSyncActivity::class.java))
        }
        binding.rowExport.setOnClickListener {
            startActivity(Intent(requireContext(), ExportActivity::class.java))
        }
        binding.rowPeriod.setOnClickListener {
            startActivity(Intent(requireContext(), com.unischedule.ui.period.PeriodSettingsActivity::class.java))
        }
        binding.rowTheme.setOnClickListener {
            startActivity(Intent(requireContext(), com.unischedule.ui.theme.ThemeSettingsActivity::class.java))
        }
        binding.rowNetwork.setOnClickListener {
            startActivity(Intent(requireContext(), com.unischedule.ui.network.NetworkImportActivity::class.java))
        }
        binding.rowClearData.setOnClickListener { confirmClear() }
        binding.rowAbout.setOnClickListener { showAbout() }

        binding.tvVersion.text = getString(
            R.string.settings_version,
            versionName()
        )
    }

    // ---------------- 清空数据 ----------------

    private fun confirmClear() {
        // 危险操作：确认文案必须说清「删掉什么、不可恢复」，
        // 并指出误操作的补救路径（重新导入）
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_clear_title)
            .setMessage(R.string.settings_clear_message)
            .setPositiveButton(R.string.settings_clear_confirm) { _, _ ->
                clearAll()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun clearAll() {
        viewLifecycleOwner.lifecycleScope.launch {
            database.scheduleEventDao().deleteAll()
            database.importBatchDao().deleteAllBatches()
            // 课没了，闹铃窗口一并清掉
            runCatching { ReminderScheduler.reschedule(requireContext().applicationContext) }
            android.widget.Toast.makeText(
                requireContext(), R.string.settings_clear_done, android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    // ---------------- 关于 ----------------

    private fun showAbout() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.app_name)
            .setMessage(
                getString(
                    R.string.settings_about_body,
                    getString(R.string.app_name),
                    versionName()
                )
            )
            .setPositiveButton(R.string.action_confirm, null)
            .show()
    }

    private fun versionName(): String = runCatching {
        requireContext().packageManager
            .getPackageInfo(requireContext().packageName, 0).versionName
    }.getOrNull() ?: "1.0"

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
