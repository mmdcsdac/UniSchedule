package com.unischedule.ui.network

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.unischedule.R
import com.unischedule.data.network.HubWebApiConfig
import com.unischedule.data.network.HubWebApiSettings
import com.unischedule.databinding.ActivityHubWebApiConfigBinding

/**
 * 华科 HUB 网页课表的第二套配置页。
 *
 * 默认值来自真实课表页取证，平时不需要改；学校改版或要抓历史学期时
 * 在这里改域名、接口路径、学期号即可，不用等 App 发版。
 */
class HubWebApiConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHubWebApiConfigBinding
    private lateinit var settings: HubWebApiSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHubWebApiConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        settings = HubWebApiSettings(this)
        render(settings.load())

        binding.btnSaveApi.setOnClickListener {
            val cfg = HubWebApiConfig(
                baseUrl = binding.etBaseUrl.text.toString().trim(),
                currentTermPath = binding.etCurrentTerm.text.toString().trim(),
                termListPath = binding.etTermList.text.toString().trim(),
                weekRangePath = binding.etWeekRange.text.toString().trim(),
                daySchedulePath = binding.etDaySchedule.text.toString().trim(),
                termOverride = binding.etTermOverride.text.toString().trim()
            )
            if (cfg.baseUrl.isEmpty() || cfg.daySchedulePath.isEmpty()) {
                Toast.makeText(this, "服务地址与日课表接口路径不能为空", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            settings.save(cfg)
            Toast.makeText(this, "已保存华科网页接口配置", Toast.LENGTH_SHORT).show()
            finish()
        }

        binding.btnResetApi.setOnClickListener {
            settings.resetToHustDefault()
            render(HubWebApiConfig.HUST_HUB)
            Toast.makeText(this, "已恢复华科默认配置", Toast.LENGTH_SHORT).show()
        }
    }

    private fun render(cfg: HubWebApiConfig) {
        binding.etBaseUrl.setText(cfg.baseUrl)
        binding.etCurrentTerm.setText(cfg.currentTermPath)
        binding.etTermList.setText(cfg.termListPath)
        binding.etWeekRange.setText(cfg.weekRangePath)
        binding.etDaySchedule.setText(cfg.daySchedulePath)
        binding.etTermOverride.setText(cfg.termOverride)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
