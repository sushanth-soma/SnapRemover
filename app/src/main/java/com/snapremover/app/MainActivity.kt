package com.snapremover.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.snapremover.app.data.SettingsRepository
import com.snapremover.app.engine.SnapNodeMatchers
import com.snapremover.app.model.AutomationSettings
import com.snapremover.app.model.ProfileCleanupTarget
import com.snapremover.app.model.SpeedPreset
import com.snapremover.app.service.ServiceBridge
import com.snapremover.app.service.SnapAccessibilityService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var settingsRepository: SettingsRepository
    private var currentSettings = AutomationSettings()

    private lateinit var tvServiceStatus: TextView
    private lateinit var btnToggleOverlay: TextView
    private lateinit var tvBatchSizeValue: TextView
    private lateinit var seekBatchSize: SeekBar
    private lateinit var rgSpeed: RadioGroup
    private lateinit var rgProfileTarget: RadioGroup
    private lateinit var tvLiveLog: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        settingsRepository = SettingsRepository(this)
        currentSettings = settingsRepository.load()

        bindViews()
        applySettingsToViews(currentSettings)
        observeServiceState()
    }

    override fun onResume() {
        super.onResume()
        refreshServiceStatusBanner(
            connected = ServiceBridge.serviceConnected.value,
            overlayVisible = ServiceBridge.overlayVisible.value
        )
    }

    private fun bindViews() {
        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        tvBatchSizeValue = findViewById(R.id.tvBatchSizeValue)
        seekBatchSize = findViewById(R.id.seekBatchSize)
        rgSpeed = findViewById(R.id.rgSpeed)
        rgProfileTarget = findViewById(R.id.rgProfileTarget)
        tvLiveLog = findViewById(R.id.tvLiveLog)

        findViewById<TextView>(R.id.btnEnableAccessibility).setOnClickListener {
            openAccessibilitySettings()
        }

        btnToggleOverlay.setOnClickListener {
            if (!ServiceBridge.serviceConnected.value) {
                Toast.makeText(
                    this,
                    "Enable 'SnapRemover Automation' in Accessibility Settings first.",
                    Toast.LENGTH_LONG
                ).show()
                openAccessibilitySettings()
                return@setOnClickListener
            }
            val next = !ServiceBridge.overlayVisible.value
            ServiceBridge.setOverlayVisible(next)
        }

        findViewById<TextView>(R.id.btnLaunchSnapchat).setOnClickListener {
            if (ServiceBridge.serviceConnected.value && !ServiceBridge.overlayVisible.value) {
                ServiceBridge.setOverlayVisible(true)
            }
            val launchIntent = packageManager.getLaunchIntentForPackage(SnapNodeMatchers.SNAPCHAT_PACKAGE)
            if (launchIntent != null) {
                startActivity(launchIntent)
            } else {
                Toast.makeText(
                    this,
                    "Snapchat (com.snapchat.android) is not installed on this device.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        seekBatchSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val batchSize = (10 + progress).coerceIn(10, 100)
                tvBatchSizeValue.text = "$batchSize snaps"
                if (fromUser) {
                    updateAndPersistSettings(currentSettings.copy(batchSize = batchSize))
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        rgSpeed.setOnCheckedChangeListener { _, checkedId ->
            val speed = when (checkedId) {
                R.id.rbSpeedCareful -> SpeedPreset.CAREFUL
                R.id.rbSpeedFast -> SpeedPreset.FAST
                else -> SpeedPreset.BALANCED
            }
            updateAndPersistSettings(currentSettings.copy(speedPreset = speed))
        }

        rgProfileTarget.setOnCheckedChangeListener { _, checkedId ->
            val target = when (checkedId) {
                R.id.rbTargetUnfollow -> ProfileCleanupTarget.UNFOLLOW_ONLY
                R.id.rbTargetFriends -> ProfileCleanupTarget.REMOVE_FRIENDS_ONLY
                else -> ProfileCleanupTarget.BOTH
            }
            updateAndPersistSettings(currentSettings.copy(profileTarget = target))
        }

        findViewById<TextView>(R.id.btnCopyDiagnostics).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("SnapRemover Diagnostics", tvLiveLog.text))
            Toast.makeText(this, "Diagnostics copied to clipboard", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applySettingsToViews(settings: AutomationSettings) {
        val batch = settings.safeBatchSize.coerceIn(10, 100)
        seekBatchSize.progress = batch - 10
        tvBatchSizeValue.text = "$batch snaps"

        val speedId = when (settings.speedPreset) {
            SpeedPreset.CAREFUL -> R.id.rbSpeedCareful
            SpeedPreset.BALANCED -> R.id.rbSpeedBalanced
            SpeedPreset.FAST -> R.id.rbSpeedFast
        }
        rgSpeed.check(speedId)

        val targetId = when (settings.profileTarget) {
            ProfileCleanupTarget.BOTH -> R.id.rbTargetBoth
            ProfileCleanupTarget.UNFOLLOW_ONLY -> R.id.rbTargetUnfollow
            ProfileCleanupTarget.REMOVE_FRIENDS_ONLY -> R.id.rbTargetFriends
        }
        rgProfileTarget.check(targetId)
    }

    private fun updateAndPersistSettings(updated: AutomationSettings) {
        currentSettings = updated
        settingsRepository.save(updated)
        ServiceBridge.applySettings(updated)
    }

    private fun observeServiceState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        ServiceBridge.serviceConnected,
                        ServiceBridge.overlayVisible
                    ) { connected, overlayVisible ->
                        connected to overlayVisible
                    }.collect { (connected, overlayVisible) ->
                        refreshServiceStatusBanner(connected, overlayVisible)
                    }
                }

                launch {
                    combine(
                        ServiceBridge.status,
                        ServiceBridge.lastUiDump
                    ) { status, dump ->
                        buildString {
                            appendLine("Step: ${status.currentStep}")
                            appendLine("Deleted: ${status.totalMemoriesDeleted} (${status.batchesCompleted} batches) | Removed: ${status.totalProfilesRemoved}")
                            if (status.recentLogs.isNotEmpty()) {
                                appendLine("--- Recent Events ---")
                                status.recentLogs.take(8).forEach { appendLine("• $it") }
                            }
                            if (dump.isNotBlank()) {
                                appendLine("--- Last Inspect UI Dump ---")
                                append(dump)
                            }
                        }
                    }.collect { text ->
                        tvLiveLog.text = text
                    }
                }
            }
        }
    }

    private fun refreshServiceStatusBanner(connected: Boolean, overlayVisible: Boolean) {
        val enabledInSettings = isAccessibilityServiceEnabledInSettings()
        when {
            connected -> {
                tvServiceStatus.text = if (overlayVisible) {
                    "Status: Connected & Overlay Active"
                } else {
                    "Status: Connected (Overlay Hidden)"
                }
                tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.sr_green))
                btnToggleOverlay.text = if (overlayVisible) "Hide Overlay" else "Show Overlay"
            }
            enabledInSettings -> {
                tvServiceStatus.text = "Status: Enabled in Settings (waiting for Android bind; toggle off/on if stuck)"
                tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.sr_amber))
                btnToggleOverlay.text = "Show Overlay"
            }
            else -> {
                tvServiceStatus.text = "Status: Not Enabled"
                tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.sr_amber))
                btnToggleOverlay.text = "Show Overlay"
            }
        }
    }

    private fun openAccessibilitySettings() {
        Toast.makeText(
            this,
            "Find 'SnapRemover Automation' (under Installed Apps) and turn it ON.",
            Toast.LENGTH_LONG
        ).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun isAccessibilityServiceEnabledInSettings(): Boolean {
        val expectedComponent = ComponentName(this, SnapAccessibilityService::class.java)
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val component = ComponentName.unflattenFromString(splitter.next())
            if (component == expectedComponent) return true
        }
        return false
    }
}
