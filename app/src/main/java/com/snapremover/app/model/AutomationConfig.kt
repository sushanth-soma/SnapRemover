package com.snapremover.app.model

enum class AutomationMode {
    IDLE,
    DELETE_MEMORIES,
    CLEAN_PROFILE
}

enum class ProfileCleanupTarget {
    BOTH,
    UNFOLLOW_ONLY,
    REMOVE_FRIENDS_ONLY
}

enum class SpeedPreset(val label: String, val stepDelayMs: Long, val scrollSettleMs: Long) {
    CAREFUL("Careful", 900L, 1100L),
    BALANCED("Balanced", 550L, 800L),
    FAST("Fast", 350L, 550L)
}

data class AutomationSettings(
    val batchSize: Int = 100,
    val speedPreset: SpeedPreset = SpeedPreset.BALANCED,
    val profileTarget: ProfileCleanupTarget = ProfileCleanupTarget.BOTH,
    val maxEmptyScrolls: Int = 4
) {
    val safeBatchSize: Int
        get() = batchSize.coerceIn(1, 100)
}

data class AutomationStatus(
    val mode: AutomationMode = AutomationMode.IDLE,
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val batchSelectedCount: Int = 0,
    val batchTargetCount: Int = 100,
    val batchesCompleted: Int = 0,
    val totalMemoriesDeleted: Int = 0,
    val totalProfilesRemoved: Int = 0,
    val currentStep: String = "Ready. Open Snapchat Memories or Profile.",
    val recentLogs: List<String> = emptyList()
)
