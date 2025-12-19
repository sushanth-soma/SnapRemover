package com.snapremover.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.snapremover.app.data.SettingsRepository
import com.snapremover.app.engine.AutomationDriver
import com.snapremover.app.engine.SnapAutomationEngine
import com.snapremover.app.engine.SnapNodeMatchers
import com.snapremover.app.model.AutomationSettings
import com.snapremover.app.model.NodeBounds
import com.snapremover.app.model.UiNodeSnapshot
import com.snapremover.app.overlay.FloatingOverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class SnapAccessibilityService : AccessibilityService(), AutomationDriver {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: SnapAutomationEngine
    private lateinit var settingsRepository: SettingsRepository
    private var overlayController: FloatingOverlayController? = null

    private val liveNodes = HashMap<Int, AccessibilityNodeInfo>(256)
    private var nextNodeId = 1

    override fun onServiceConnected() {
        super.onServiceConnected()
        settingsRepository = SettingsRepository(this)
        engine = SnapAutomationEngine(driver = this, scope = serviceScope).apply {
            settings = settingsRepository.load()
        }

        overlayController = FloatingOverlayController(
            context = this,
            onStartMemories = { engine.startMemoriesDeletion() },
            onStartProfile = { engine.startProfileCleanup() },
            onTogglePause = { engine.togglePause() },
            onStop = { engine.stop() },
            onInspectUi = {
                val dump = engine.dumpCurrentTree()
                ServiceBridge.updateLastUiDump(dump)
            },
            onResetStats = { engine.resetCounters() },
            onCloseOverlay = { setOverlayVisible(false) }
        )

        ServiceBridge.attachService(this)
        setOverlayVisible(true)

        serviceScope.launch {
            engine.status.collectLatest { status ->
                ServiceBridge.updateStatus(status)
                overlayController?.render(status)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // State machine polls snapshots on demand via captureSnapshot().
    }

    override fun onInterrupt() {
        engine.stop("Accessibility service interrupted")
    }

    override fun onDestroy() {
        engine.stop("Service disconnected")
        overlayController?.hide()
        clearLiveNodeCache()
        ServiceBridge.detachService()
        serviceScope.cancel()
        super.onDestroy()
    }

    fun setOverlayVisible(visible: Boolean) {
        val controller = overlayController ?: return
        if (visible) {
            controller.show()
            controller.render(engine.status.value)
        } else {
            controller.hide()
        }
        ServiceBridge.updateOverlayVisible(controller.isShowing)
    }

    fun updateSettings(settings: AutomationSettings) {
        if (::engine.isInitialized) {
            engine.settings = settings
        }
    }

    fun stopAutomation() {
        if (::engine.isInitialized) {
            engine.stop()
        }
    }

    // --- AutomationDriver ---

    override fun screenWidth(): Int {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels
    }

    override fun screenHeight(): Int {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return metrics.heightPixels
    }

    override fun captureSnapshot(): UiNodeSnapshot? {
        val rootNode = findTargetWindowRoot() ?: return null
        clearLiveNodeCache()
        nextNodeId = 1
        return convertNode(rootNode, depth = 0)
    }

    override suspend fun clickNode(node: UiNodeSnapshot): Boolean {
        val target = liveNodes[node.nodeId] ?: return false
        return runCatching {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }.getOrDefault(false)
    }

    override suspend fun longClickNode(node: UiNodeSnapshot): Boolean {
        val target = liveNodes[node.nodeId] ?: return false
        return runCatching {
            target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        }.getOrDefault(false)
    }

    override suspend fun tapAt(x: Int, y: Int): Boolean {
        return dispatchPathGesture(
            Path().apply { moveTo(x.toFloat(), y.toFloat()) },
            durationMs = 55L
        )
    }

    override suspend fun longPressAt(x: Int, y: Int, durationMs: Long): Boolean {
        return dispatchPathGesture(
            Path().apply { moveTo(x.toFloat(), y.toFloat()) },
            durationMs = durationMs
        )
    }

    override suspend fun swipe(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long
    ): Boolean {
        val path = Path().apply {
            moveTo(startX.toFloat(), startY.toFloat())
            lineTo(endX.toFloat(), endY.toFloat())
        }
        return dispatchPathGesture(path, durationMs = durationMs)
    }

    override suspend fun navigateBack(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private suspend fun dispatchPathGesture(path: Path, durationMs: Long): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(30L)))
            .build()

        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    private fun findTargetWindowRoot(): AccessibilityNodeInfo? {
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        // Prefer Snapchat's application window directly (ignoring our own overlay window)
        val snapchatWindow = allWindows.firstOrNull { win ->
            val pkg = win.root?.packageName?.toString()
            pkg == SnapNodeMatchers.SNAPCHAT_PACKAGE
        }
        if (snapchatWindow?.root != null) {
            return snapchatWindow.root
        }

        // Next prefer any active application window that isn't SnapRemover itself
        val otherAppWindow = allWindows.firstOrNull { win ->
            val pkg = win.root?.packageName?.toString()
            win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                pkg != null &&
                pkg != packageName
        }
        if (otherAppWindow?.root != null) {
            return otherAppWindow.root
        }

        val activeRoot = rootInActiveWindow
        if (activeRoot != null && activeRoot.packageName?.toString() != packageName) {
            return activeRoot
        }
        return activeRoot
    }

    private fun convertNode(node: AccessibilityNodeInfo, depth: Int): UiNodeSnapshot {
        val id = nextNodeId++
        liveNodes[id] = node

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val bounds = NodeBounds(rect.left, rect.top, rect.right, rect.bottom)

        val children = if (depth < 24) {
            val list = ArrayList<UiNodeSnapshot>(node.childCount)
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                list.add(convertNode(child, depth + 1))
            }
            list
        } else {
            emptyList()
        }

        @Suppress("DEPRECATION")
        val checked = node.isChecked

        return UiNodeSnapshot(
            nodeId = id,
            packageName = node.packageName?.toString().orEmpty(),
            viewIdResourceName = node.viewIdResourceName.orEmpty(),
            className = node.className?.toString().orEmpty(),
            text = node.text?.toString().orEmpty(),
            contentDesc = node.contentDescription?.toString().orEmpty(),
            bounds = bounds,
            isClickable = node.isClickable,
            isLongClickable = node.isLongClickable,
            isCheckable = node.isCheckable,
            isChecked = checked,
            isSelected = node.isSelected,
            isScrollable = node.isScrollable,
            isEnabled = node.isEnabled,
            isVisibleToUser = node.isVisibleToUser,
            depth = depth,
            children = children
        )
    }

    private fun clearLiveNodeCache() {
        liveNodes.clear()
    }
}
