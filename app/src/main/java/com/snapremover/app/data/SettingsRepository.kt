package com.snapremover.app.data

import android.content.Context
import com.snapremover.app.model.AutomationSettings
import com.snapremover.app.model.ProfileCleanupTarget
import com.snapremover.app.model.SpeedPreset

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("snap_remover_prefs", Context.MODE_PRIVATE)

    fun load(): AutomationSettings {
        val batchSize = prefs.getInt(KEY_BATCH_SIZE, 100).coerceIn(1, 100)
        val speedName = prefs.getString(KEY_SPEED, SpeedPreset.BALANCED.name) ?: SpeedPreset.BALANCED.name
        val targetName = prefs.getString(KEY_PROFILE_TARGET, ProfileCleanupTarget.BOTH.name) ?: ProfileCleanupTarget.BOTH.name

        val speed = SpeedPreset.entries.firstOrNull { it.name == speedName } ?: SpeedPreset.BALANCED
        val target = ProfileCleanupTarget.entries.firstOrNull { it.name == targetName } ?: ProfileCleanupTarget.BOTH

        return AutomationSettings(
            batchSize = batchSize,
            speedPreset = speed,
            profileTarget = target
        )
    }

    fun save(settings: AutomationSettings) {
        prefs.edit()
            .putInt(KEY_BATCH_SIZE, settings.safeBatchSize)
            .putString(KEY_SPEED, settings.speedPreset.name)
            .putString(KEY_PROFILE_TARGET, settings.profileTarget.name)
            .apply()
    }

    private companion object {
        const val KEY_BATCH_SIZE = "batch_size"
        const val KEY_SPEED = "speed_preset"
        const val KEY_PROFILE_TARGET = "profile_target"
    }
}
