package com.snapremover.app.engine

import com.snapremover.app.model.AutomationMode
import com.snapremover.app.model.AutomationSettings
import com.snapremover.app.model.NodeBounds
import com.snapremover.app.model.SpeedPreset
import com.snapremover.app.model.UiNodeSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SnapAutomationEngineTest {

    private class FakeMemoriesDriver(initialCount: Int) : AutomationDriver {
        var remainingMemories = initialCount
        var inSelectionMode = false
        val selectedIndices = linkedSetOf<Int>()
        var scrollOffset = 0
        var confirmVisible = false
        var deleteSheetVisible = false

        private val pageSize = 6

        override fun screenWidth() = 1080
        override fun screenHeight() = 2400

        override fun captureSnapshot(): UiNodeSnapshot {
            val children = mutableListOf<UiNodeSnapshot>()
            var id = 2

            if (confirmVisible) {
                children += UiNodeSnapshot(
                    nodeId = id++,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.Button",
                    text = "Delete Snaps",
                    contentDesc = "",
                    bounds = NodeBounds(560, 1400, 960, 1520),
                    isClickable = true,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1
                )
            } else {
                if (inSelectionMode) {
                    children += UiNodeSnapshot(
                        nodeId = id++,
                        packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                        viewIdResourceName = "",
                        className = "android.widget.TextView",
                        text = "${selectedIndices.size} selected",
                        contentDesc = "",
                        bounds = NodeBounds(140, 120, 420, 180),
                        isClickable = false,
                        isLongClickable = false,
                        isCheckable = false,
                        isChecked = false,
                        isSelected = false,
                        isScrollable = false,
                        isEnabled = true,
                        isVisibleToUser = true,
                        depth = 1
                    )
                    children += UiNodeSnapshot(
                        nodeId = id++,
                        packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                        viewIdResourceName = "com.snapchat.android:id/delete_button",
                        className = "android.widget.Button",
                        text = "Delete",
                        contentDesc = "Delete",
                        bounds = NodeBounds(420, 2140, 660, 2260),
                        isClickable = true,
                        isLongClickable = false,
                        isCheckable = false,
                        isChecked = false,
                        isSelected = false,
                        isScrollable = false,
                        isEnabled = true,
                        isVisibleToUser = true,
                        depth = 1
                    )
                }

                val endIdx = (scrollOffset + pageSize).coerceAtMost(remainingMemories)
                for (idx in scrollOffset until endIdx) {
                    val localIdx = idx - scrollOffset
                    val col = localIdx % 3
                    val row = localIdx / 3
                    val left = 20 + col * 350
                    val top = 460 + row * 480
                    val isSel = idx in selectedIndices
                    children += UiNodeSnapshot(
                        nodeId = 1000 + idx,
                        packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                        viewIdResourceName = "",
                        className = "android.widget.FrameLayout",
                        text = "",
                        contentDesc = if (isSel) "Selected" else "Memory $idx",
                        bounds = NodeBounds(left, top, left + 320, top + 440),
                        isClickable = true,
                        isLongClickable = true,
                        isCheckable = false,
                        isChecked = isSel,
                        isSelected = isSel,
                        isScrollable = false,
                        isEnabled = true,
                        isVisibleToUser = true,
                        depth = 2
                    )
                }
            }

            return UiNodeSnapshot(
                nodeId = 1,
                packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                viewIdResourceName = "",
                className = "android.widget.FrameLayout",
                text = "",
                contentDesc = "",
                bounds = NodeBounds(0, 0, 1080, 2400),
                isClickable = false,
                isLongClickable = false,
                isCheckable = false,
                isChecked = false,
                isSelected = false,
                isScrollable = false,
                isEnabled = true,
                isVisibleToUser = true,
                depth = 0,
                children = children
            )
        }

        override suspend fun clickNode(node: UiNodeSnapshot): Boolean {
            when {
                node.text == "Delete" -> {
                    confirmVisible = true
                    return true
                }
                node.text == "Delete Snaps" -> {
                    remainingMemories = (remainingMemories - selectedIndices.size).coerceAtLeast(0)
                    selectedIndices.clear()
                    inSelectionMode = false
                    confirmVisible = false
                    deleteSheetVisible = false
                    scrollOffset = 0
                    return true
                }
                node.nodeId >= 1000 -> {
                    val idx = node.nodeId - 1000
                    if (idx in selectedIndices) {
                        selectedIndices.remove(idx)
                    } else {
                        selectedIndices.add(idx)
                    }
                    return true
                }
            }
            return false
        }

        override suspend fun longClickNode(node: UiNodeSnapshot): Boolean {
            if (node.nodeId >= 1000) {
                inSelectionMode = true
                selectedIndices.add(node.nodeId - 1000)
                return true
            }
            return false
        }

        override suspend fun tapAt(x: Int, y: Int) = true
        override suspend fun longPressAt(x: Int, y: Int, durationMs: Long) = true

        override suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long): Boolean {
            if (scrollOffset + pageSize < remainingMemories) {
                scrollOffset = (scrollOffset + 3).coerceAtMost((remainingMemories - 1).coerceAtLeast(0))
            }
            return true
        }

        override suspend fun navigateBack() = true
    }

    private class FakeProfileDriver(initialNames: List<String>) : AutomationDriver {
        val accounts = initialNames.toMutableList()
        var openedAccount: String? = null
        var manageFriendshipOpen = false
        var confirmRemoveOpen = false

        override fun screenWidth() = 1080
        override fun screenHeight() = 2400

        override fun captureSnapshot(): UiNodeSnapshot {
            val children = mutableListOf<UiNodeSnapshot>()
            var id = 2

            when {
                confirmRemoveOpen -> {
                    children += node(id++, "Remove", clickable = true, bounds = NodeBounds(560, 1400, 940, 1520), cls = "android.widget.Button")
                }
                openedAccount != null && manageFriendshipOpen -> {
                    children += node(id++, "Remove Friend", clickable = true, bounds = NodeBounds(100, 1300, 980, 1420), cls = "android.widget.Button")
                }
                openedAccount != null -> {
                    children += node(id++, openedAccount!!, clickable = false, bounds = NodeBounds(100, 300, 700, 380))
                    children += node(id++, "Manage Friendship", clickable = true, bounds = NodeBounds(100, 1200, 980, 1320), cls = "android.widget.Button")
                }
                else -> {
                    accounts.forEachIndexed { idx, name ->
                        val top = 420 + idx * 180
                        val rowChild = node(id++, name, clickable = false, bounds = NodeBounds(160, top + 30, 620, top + 90))
                        children += UiNodeSnapshot(
                            nodeId = 2000 + idx,
                            packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                            viewIdResourceName = "",
                            className = "android.widget.LinearLayout",
                            text = "",
                            contentDesc = "",
                            bounds = NodeBounds(0, top, 1080, top + 160),
                            isClickable = true,
                            isLongClickable = false,
                            isCheckable = false,
                            isChecked = false,
                            isSelected = false,
                            isScrollable = false,
                            isEnabled = true,
                            isVisibleToUser = true,
                            depth = 1,
                            children = listOf(rowChild)
                        )
                    }
                }
            }

            return UiNodeSnapshot(
                nodeId = 1,
                packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                viewIdResourceName = "",
                className = "android.widget.FrameLayout",
                text = "",
                contentDesc = "",
                bounds = NodeBounds(0, 0, 1080, 2400),
                isClickable = false,
                isLongClickable = false,
                isCheckable = false,
                isChecked = false,
                isSelected = false,
                isScrollable = false,
                isEnabled = true,
                isVisibleToUser = true,
                depth = 0,
                children = children
            )
        }

        private fun node(
            id: Int,
            text: String,
            clickable: Boolean,
            bounds: NodeBounds,
            cls: String = "android.widget.TextView"
        ) = UiNodeSnapshot(
            nodeId = id,
            packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
            viewIdResourceName = "",
            className = cls,
            text = text,
            contentDesc = "",
            bounds = bounds,
            isClickable = clickable,
            isLongClickable = false,
            isCheckable = false,
            isChecked = false,
            isSelected = false,
            isScrollable = false,
            isEnabled = true,
            isVisibleToUser = true,
            depth = 2
        )

        override suspend fun clickNode(node: UiNodeSnapshot): Boolean {
            when {
                node.nodeId >= 2000 -> {
                    val idx = node.nodeId - 2000
                    if (idx in accounts.indices) {
                        openedAccount = accounts[idx]
                        return true
                    }
                }
                node.text == "Manage Friendship" -> {
                    manageFriendshipOpen = true
                    return true
                }
                node.text == "Remove Friend" -> {
                    confirmRemoveOpen = true
                    return true
                }
                node.text == "Remove" -> {
                    openedAccount?.let { accounts.remove(it) }
                    confirmRemoveOpen = false
                    manageFriendshipOpen = false
                    openedAccount = null
                    return true
                }
            }
            return false
        }

        override suspend fun longClickNode(node: UiNodeSnapshot) = false
        override suspend fun tapAt(x: Int, y: Int) = true
        override suspend fun longPressAt(x: Int, y: Int, durationMs: Long) = true
        override suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long) = true
        override suspend fun navigateBack(): Boolean {
            confirmRemoveOpen = false
            manageFriendshipOpen = false
            openedAccount = null
            return true
        }
    }

    @Test
    fun memoriesLoop_deletesAllMemoriesInBatchesOfTen() = runBlocking {
        val driver = FakeMemoriesDriver(initialCount = 24)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = SnapAutomationEngine(driver, scope).apply {
            settings = AutomationSettings(
                batchSize = 10,
                speedPreset = SpeedPreset.FAST,
                maxEmptyScrolls = 2
            )
        }

        engine.startMemoriesDeletion()
        val deadline = System.currentTimeMillis() + 35_000L
        while (engine.status.value.isRunning && System.currentTimeMillis() < deadline) {
            delay(50L)
        }

        val finalStatus = engine.status.value
        assertFalse(finalStatus.isRunning)
        assertEquals(AutomationMode.IDLE, finalStatus.mode)
        assertEquals(0, driver.remainingMemories)
        assertEquals(24, finalStatus.totalMemoriesDeleted)
        assertEquals(3, finalStatus.batchesCompleted)

        scope.cancel()
    }

    @Test
    fun profileCleanupLoop_removesAllFriendsOneByOne() = runBlocking {
        val driver = FakeProfileDriver(listOf("Alice", "Bob", "Charlie"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = SnapAutomationEngine(driver, scope).apply {
            settings = AutomationSettings(
                speedPreset = SpeedPreset.FAST,
                maxEmptyScrolls = 2
            )
        }

        engine.startProfileCleanup()
        val deadline = System.currentTimeMillis() + 15_000L
        while (engine.status.value.isRunning && System.currentTimeMillis() < deadline) {
            delay(50L)
        }

        val finalStatus = engine.status.value
        assertFalse(finalStatus.isRunning)
        assertEquals(0, driver.accounts.size)
        assertEquals(3, finalStatus.totalProfilesRemoved)

        scope.cancel()
    }

    private class FakeFollowingEditDriver(initialNames: List<String>) : AutomationDriver {
        val following = initialNames.toMutableList()
        var inEditMode = false
        var pendingConfirmName: String? = null
        var removedBannerName: String? = null

        override fun screenWidth() = 1080
        override fun screenHeight() = 2400

        override fun captureSnapshot(): UiNodeSnapshot {
            val children = mutableListOf<UiNodeSnapshot>()
            var id = 2

            if (removedBannerName != null) {
                // Simulate Snapchat's purple "You've removed <name>" banner covering "Following" & "Done"
                children += UiNodeSnapshot(
                    nodeId = id++,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.TextView",
                    text = "You've removed $removedBannerName",
                    contentDesc = "",
                    bounds = NodeBounds(0, 75, 1080, 175),
                    isClickable = false,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1
                )
            } else {
                children += UiNodeSnapshot(
                    nodeId = id++,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.TextView",
                    text = "Following",
                    contentDesc = "",
                    bounds = NodeBounds(420, 110, 660, 175),
                    isClickable = false,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1
                )
                children += UiNodeSnapshot(
                    nodeId = id++,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.TextView",
                    text = if (inEditMode) "Done" else "Edit",
                    contentDesc = "",
                    bounds = NodeBounds(930, 110, 1055, 175),
                    isClickable = true,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1
                )
            }
            children += UiNodeSnapshot(
                nodeId = id++,
                packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                viewIdResourceName = "",
                className = "android.widget.TextView",
                text = "Manage accounts followed and notifications",
                contentDesc = "",
                bounds = NodeBounds(240, 185, 840, 230),
                isClickable = false,
                isLongClickable = false,
                isCheckable = false,
                isChecked = false,
                isSelected = false,
                isScrollable = false,
                isEnabled = true,
                isVisibleToUser = true,
                depth = 1
            )

            following.forEachIndexed { idx, name ->
                val top = 260 + idx * 170
                val nameNode = UiNodeSnapshot(
                    nodeId = id++,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.TextView",
                    text = name,
                    contentDesc = "",
                    bounds = NodeBounds(190, top + 40, 700, top + 110),
                    isClickable = false,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 2
                )
                val rightIcon = UiNodeSnapshot(
                    nodeId = 3000 + idx,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.ImageView",
                    text = "",
                    contentDesc = "",
                    bounds = NodeBounds(950, top + 35, 1030, top + 115),
                    isClickable = true,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 2
                )
                children += UiNodeSnapshot(
                    nodeId = 4000 + idx,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.LinearLayout",
                    text = "",
                    contentDesc = "",
                    bounds = NodeBounds(0, top, 1080, top + 150),
                    isClickable = true,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1,
                    children = listOf(nameNode, rightIcon)
                )
            }

            if (pendingConfirmName != null) {
                children += UiNodeSnapshot(
                    nodeId = id++,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.TextView",
                    text = "Remove?",
                    contentDesc = "",
                    bounds = NodeBounds(400, 950, 680, 1020),
                    isClickable = false,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1
                )
                children += UiNodeSnapshot(
                    nodeId = 5001,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.TextView",
                    text = "Yes",
                    contentDesc = "",
                    bounds = NodeBounds(250, 1200, 830, 1320),
                    isClickable = true,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1
                )
                children += UiNodeSnapshot(
                    nodeId = 5002,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.TextView",
                    text = "Cancel",
                    contentDesc = "",
                    bounds = NodeBounds(250, 1360, 830, 1460),
                    isClickable = true,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1
                )
            }

            return UiNodeSnapshot(
                nodeId = 1,
                packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                viewIdResourceName = "",
                className = "android.widget.FrameLayout",
                text = "",
                contentDesc = "",
                bounds = NodeBounds(0, 0, 1080, 2400),
                isClickable = false,
                isLongClickable = false,
                isCheckable = false,
                isChecked = false,
                isSelected = false,
                isScrollable = false,
                isEnabled = true,
                isVisibleToUser = true,
                depth = 0,
                children = children
            )
        }

        override suspend fun clickNode(node: UiNodeSnapshot): Boolean {
            when {
                node.text == "Edit" -> {
                    inEditMode = true
                    return true
                }
                node.nodeId == 5001 -> {
                    pendingConfirmName?.let {
                        following.remove(it)
                        removedBannerName = it
                    }
                    pendingConfirmName = null
                    return true
                }
                inEditMode && node.nodeId in 3000 until 4000 -> {
                    val idx = node.nodeId - 3000
                    if (idx in following.indices) {
                        removedBannerName = null
                        pendingConfirmName = following[idx]
                        return true
                    }
                }
            }
            return false
        }

        override suspend fun longClickNode(node: UiNodeSnapshot) = false
        override suspend fun tapAt(x: Int, y: Int) = true
        override suspend fun longPressAt(x: Int, y: Int, durationMs: Long) = true
        override suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long) = true
        override suspend fun navigateBack() = true
    }

    @Test
    fun followingEditFlow_clicksEditThenTopCrossAndYesForWholeList() = runBlocking {
        val driver = FakeFollowingEditDriver(listOf("Aarna", "Adrija", "Adrija Bose", "Akshika"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = SnapAutomationEngine(driver, scope).apply {
            settings = AutomationSettings(
                speedPreset = SpeedPreset.FAST,
                maxEmptyScrolls = 2
            )
        }

        engine.startProfileCleanup()
        val deadline = System.currentTimeMillis() + 20_000L
        while (engine.status.value.isRunning && System.currentTimeMillis() < deadline) {
            delay(50L)
        }

        val finalStatus = engine.status.value
        assertFalse(finalStatus.isRunning)
        assertEquals(0, driver.following.size)
        assertEquals(4, finalStatus.totalProfilesRemoved)

        scope.cancel()
    }

    private class FakeFollowingSurfaceFallbackDriver(initialNames: List<String>) : AutomationDriver {
        val following = initialNames.toMutableList()
        var inEditMode = false
        var profileOpenedOnSurface = false
        var pendingConfirmName: String? = null
        var backPressCount = 0
        var tapAttemptsOnFirst = 0

        override fun screenWidth() = 1080
        override fun screenHeight() = 2400

        override fun captureSnapshot(): UiNodeSnapshot {
            val children = mutableListOf<UiNodeSnapshot>()
            var id = 2
            children += UiNodeSnapshot(
                nodeId = id++,
                packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                viewIdResourceName = "",
                className = "android.widget.TextView",
                text = "Following",
                contentDesc = "",
                bounds = NodeBounds(94, 100, 1005, 184),
                isClickable = false,
                isLongClickable = false,
                isCheckable = false,
                isChecked = false,
                isSelected = false,
                isScrollable = false,
                isEnabled = true,
                isVisibleToUser = true,
                depth = 1
            )
            children += UiNodeSnapshot(
                nodeId = id++,
                packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                viewIdResourceName = "",
                className = "android.widget.TextView",
                text = if (inEditMode) "Done" else "Edit",
                contentDesc = "",
                bounds = NodeBounds(969, 113, 1061, 171),
                isClickable = true,
                isLongClickable = false,
                isCheckable = false,
                isChecked = false,
                isSelected = false,
                isScrollable = false,
                isEnabled = true,
                isVisibleToUser = true,
                depth = 1
            )
            children += UiNodeSnapshot(
                nodeId = id++,
                packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                viewIdResourceName = "",
                className = "android.widget.TextView",
                text = "Manage accounts followed and notifications",
                contentDesc = "",
                bounds = NodeBounds(9, 184, 1071, 224),
                isClickable = false,
                isLongClickable = false,
                isCheckable = false,
                isChecked = false,
                isSelected = false,
                isScrollable = false,
                isEnabled = true,
                isVisibleToUser = true,
                depth = 1
            )

            following.forEachIndexed { idx, name ->
                val top = 224 + idx * 156
                val labelNode = UiNodeSnapshot(
                    nodeId = id++,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "javaClass",
                    text = name,
                    contentDesc = "",
                    bounds = NodeBounds(200, top + 46, 440, top + 108),
                    isClickable = false,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 3
                )
                children += UiNodeSnapshot(
                    nodeId = 4000 + idx,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.view.View",
                    text = "",
                    contentDesc = "",
                    bounds = NodeBounds(37, top, 1043, top + 154),
                    isClickable = true,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 2,
                    children = listOf(labelNode)
                )
            }

            if (pendingConfirmName != null) {
                children += UiNodeSnapshot(
                    nodeId = 5001,
                    packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                    viewIdResourceName = "",
                    className = "android.widget.TextView",
                    text = "Yes",
                    contentDesc = "",
                    bounds = NodeBounds(250, 1200, 830, 1320),
                    isClickable = true,
                    isLongClickable = false,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isScrollable = false,
                    isEnabled = true,
                    isVisibleToUser = true,
                    depth = 1
                )
            }

            return UiNodeSnapshot(
                nodeId = 1,
                packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
                viewIdResourceName = "",
                className = "android.widget.FrameLayout",
                text = "",
                contentDesc = "",
                bounds = NodeBounds(0, 0, 1080, 2400),
                isClickable = false,
                isLongClickable = false,
                isCheckable = false,
                isChecked = false,
                isSelected = false,
                isScrollable = false,
                isEnabled = true,
                isVisibleToUser = true,
                depth = 0,
                children = children
            )
        }

        override suspend fun clickNode(node: UiNodeSnapshot): Boolean {
            when {
                node.text == "Edit" -> {
                    inEditMode = true
                    return true
                }
                node.nodeId == 5001 -> {
                    pendingConfirmName?.let { following.remove(it) }
                    pendingConfirmName = null
                    return true
                }
            }
            return false
        }

        override suspend fun longClickNode(node: UiNodeSnapshot) = false

        override suspend fun tapAt(x: Int, y: Int): Boolean {
            if (!inEditMode || profileOpenedOnSurface || following.isEmpty()) return false
            tapAttemptsOnFirst++
            // First tap simulates missing X and opening user's profile on SurfaceView;
            // retry after Back succeeds and opens Remove? dialog.
            if (tapAttemptsOnFirst == 1) {
                profileOpenedOnSurface = true
            } else {
                pendingConfirmName = following.first()
            }
            return true
        }

        override suspend fun longPressAt(x: Int, y: Int, durationMs: Long) = true
        override suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long) = true
        override suspend fun navigateBack(): Boolean {
            backPressCount++
            profileOpenedOnSurface = false
            return true
        }
    }

    @Test
    fun followingEditFlow_pressesBackAndRetriesXWhenProfileOpens() = runBlocking {
        val driver = FakeFollowingSurfaceFallbackDriver(listOf("Anshu Mishra", "Ash"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = SnapAutomationEngine(driver, scope).apply {
            settings = AutomationSettings(
                speedPreset = SpeedPreset.FAST,
                maxEmptyScrolls = 2
            )
        }

        engine.startProfileCleanup()
        val deadline = System.currentTimeMillis() + 20_000L
        while (engine.status.value.isRunning && System.currentTimeMillis() < deadline) {
            delay(50L)
        }

        val finalStatus = engine.status.value
        assertFalse(finalStatus.isRunning)
        assertEquals(0, driver.following.size)
        assertEquals(2, finalStatus.totalProfilesRemoved)
        assertEquals(1, driver.backPressCount)

        scope.cancel()
    }
}
