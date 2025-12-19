package com.snapremover.app.service

import com.snapremover.app.model.AutomationSettings
import com.snapremover.app.model.AutomationStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object ServiceBridge {
    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val _overlayVisible = MutableStateFlow(false)
    val overlayVisible: StateFlow<Boolean> = _overlayVisible.asStateFlow()

    private val _status = MutableStateFlow(AutomationStatus())
    val status: StateFlow<AutomationStatus> = _status.asStateFlow()

    private val _lastUiDump = MutableStateFlow("")
    val lastUiDump: StateFlow<String> = _lastUiDump.asStateFlow()

    @Volatile
    private var serviceRef: SnapAccessibilityService? = null

    fun attachService(service: SnapAccessibilityService) {
        serviceRef = service
        _serviceConnected.value = true
    }

    fun detachService() {
        serviceRef = null
        _serviceConnected.value = false
        _overlayVisible.value = false
    }

    fun updateStatus(status: AutomationStatus) {
        _status.value = status
    }

    fun updateOverlayVisible(visible: Boolean) {
        _overlayVisible.value = visible
    }

    fun updateLastUiDump(dump: String) {
        _lastUiDump.value = dump
    }

    fun setOverlayVisible(visible: Boolean) {
        serviceRef?.setOverlayVisible(visible)
    }

    fun applySettings(settings: AutomationSettings) {
        serviceRef?.updateSettings(settings)
    }

    fun stopAutomation() {
        serviceRef?.stopAutomation()
    }
}
