package com.snapremover.app.engine

import com.snapremover.app.model.AutomationMode
import com.snapremover.app.model.AutomationSettings
import com.snapremover.app.model.AutomationStatus
import com.snapremover.app.model.NodeBounds
import com.snapremover.app.model.ProfileCleanupTarget
import com.snapremover.app.model.UiNodeSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

interface AutomationDriver {
    fun screenWidth(): Int
    fun screenHeight(): Int
    fun captureSnapshot(): UiNodeSnapshot?
    suspend fun clickNode(node: UiNodeSnapshot): Boolean
    suspend fun longClickNode(node: UiNodeSnapshot): Boolean
    suspend fun tapAt(x: Int, y: Int): Boolean
    suspend fun longPressAt(x: Int, y: Int, durationMs: Long = 650L): Boolean
    suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long = 420L): Boolean
    suspend fun navigateBack(): Boolean
}

class SnapAutomationEngine(
    private val driver: AutomationDriver,
    private val scope: CoroutineScope
) {
    private val _status = MutableStateFlow(AutomationStatus())
    val status: StateFlow<AutomationStatus> = _status.asStateFlow()

    @Volatile
    var settings: AutomationSettings = AutomationSettings()

    private var activeJob: Job? = null

    fun startMemoriesDeletion() {
        startMode(AutomationMode.DELETE_MEMORIES) { runMemoriesLoop() }
    }

    fun startProfileCleanup() {
        startMode(AutomationMode.CLEAN_PROFILE) { runProfileCleanupLoop() }
    }

    fun togglePause() {
        val current = _status.value
        if (!current.isRunning) return
        val nextPaused = !current.isPaused
        updateStatus(
            isPaused = nextPaused,
            currentStep = if (nextPaused) "Paused by user" else "Resuming..."
        )
        addLog(if (nextPaused) "Paused" else "Resumed")
    }

    fun stop(reason: String = "Stopped by user") {
        activeJob?.cancel()
        activeJob = null
        val cur = _status.value
        _status.value = cur.copy(
            mode = AutomationMode.IDLE,
            isRunning = false,
            isPaused = false,
            currentStep = reason
        )
        addLog(reason)
    }

    fun resetCounters() {
        val cur = _status.value
        _status.value = cur.copy(
            batchSelectedCount = 0,
            batchesCompleted = 0,
            totalMemoriesDeleted = 0,
            totalProfilesRemoved = 0
        )
    }

    fun dumpCurrentTree(): String {
        val snapshot = driver.captureSnapshot() ?: return "No active window snapshot available."
        val flat = snapshot.flatten()
        val dump = "pkg=${snapshot.packageName} (${driver.screenWidth()}x${driver.screenHeight()})\n" +
            SnapNodeMatchers.formatTreeDump(flat)
        addLog("Captured UI dump (${flat.size} nodes)")
        return dump
    }

    private fun startMode(mode: AutomationMode, block: suspend () -> Unit) {
        activeJob?.cancel()
        val targetBatch = settings.safeBatchSize
        _status.value = _status.value.copy(
            mode = mode,
            isRunning = true,
            isPaused = false,
            batchSelectedCount = 0,
            batchTargetCount = targetBatch,
            currentStep = if (mode == AutomationMode.DELETE_MEMORIES) {
                "Starting Memories batch deletion (up to $targetBatch/batch)..."
            } else {
                "Starting Following / Friends cleanup..."
            }
        )
        addLog(_status.value.currentStep)

        activeJob = scope.launch {
            try {
                block()
            } catch (_: CancellationException) {
                // Normal stop
            } catch (t: Throwable) {
                val msg = "Error: ${t.message ?: t.javaClass.simpleName}"
                addLog(msg)
                updateStatus(mode = AutomationMode.IDLE, isRunning = false, isPaused = false, currentStep = msg)
            }
        }
    }

    private suspend fun runMemoriesLoop() {
        val batchTarget = settings.safeBatchSize
        var emptyScrolls = 0
        val tappedKeys = LinkedHashSet<String>()
        var previousHeaderCount: Int? = null
        var ensureSelectAttempts = 0

        while (scope.isActive && _status.value.isRunning) {
            waitWhilePaused()
            val root = waitForSnapchatWindow() ?: continue
            val nodes = root.flatten()
            val w = driver.screenWidth()
            val h = driver.screenHeight()

            // Check if confirmation modal is already on screen
            val confirmBtn = SnapNodeMatchers.findConfirmDeleteButton(nodes)
            if (confirmBtn != null && SnapNodeMatchers.isInMemoriesSelectionMode(nodes, h).not()) {
                // Confirmation dialog may hide selection count; confirm delete
                updateStatus(currentStep = "Confirming batch deletion...")
                addLog("Tapping confirmation button: ${confirmBtn.combinedLabel}")
                tapNodeOrCenter(confirmBtn)
                waitAfterDeletion(batchTarget)
                tappedKeys.clear()
                previousHeaderCount = null
                emptyScrolls = 0
                ensureSelectAttempts = 0
                continue
            }

            if (SnapNodeMatchers.isDeletionInProgress(nodes)) {
                updateStatus(currentStep = "Deleting selected snaps...")
                delay(settings.speedPreset.scrollSettleMs)
                continue
            }

            val inSelectMode = SnapNodeMatchers.isInMemoriesSelectionMode(nodes, h)
            if (!inSelectMode) {
                val selectBtn = SnapNodeMatchers.findSelectButton(nodes, h)
                if (selectBtn != null) {
                    updateStatus(currentStep = "Entering multi-select mode...")
                    addLog("Tapping Select button")
                    tapNodeOrCenter(selectBtn)
                    ensureSelectAttempts++
                    delay(settings.speedPreset.scrollSettleMs)
                    continue
                }

                val firstTile = SnapNodeMatchers.findMemoryTiles(nodes, w, h, excludeSelected = false).firstOrNull()
                if (firstTile != null) {
                    updateStatus(currentStep = "Long-pressing first memory to select...")
                    addLog("Long-pressing first tile at (${firstTile.bounds.centerX}, ${firstTile.bounds.centerY})")
                    longPressNodeOrCenter(firstTile)
                    tappedKeys.clear()
                    tappedKeys.add(firstTile.bounds.spatialKey())
                    updateStatus(batchSelectedCount = 1, batchTargetCount = batchTarget)
                    previousHeaderCount = 1
                    ensureSelectAttempts++
                    delay(settings.speedPreset.scrollSettleMs)
                    continue
                }

                ensureSelectAttempts++
                if (ensureSelectAttempts > 6) {
                    // Try one scroll in case user is at top banner before tiles
                    scrollGridDown(w, h, ratio = 0.65f)
                    delay(settings.speedPreset.scrollSettleMs)
                    if (ensureSelectAttempts > 9) {
                        stop("No Memories tiles found. Open Snapchat Memories and press Start.")
                        return
                    }
                } else {
                    updateStatus(currentStep = "Waiting for Memories grid...")
                    delay(settings.speedPreset.stepDelayMs)
                }
                continue
            }

            ensureSelectAttempts = 0
            val headerCount = SnapNodeMatchers.parseSelectionCount(nodes, h)
            if (headerCount != null) {
                if (previousHeaderCount != null && headerCount < previousHeaderCount && _status.value.batchSelectedCount > 0) {
                    // Header count dropped unexpectedly -> likely tapped an already-selected tile.
                    addLog("Selection count dropped ($previousHeaderCount -> $headerCount); continuing carefully")
                }
                previousHeaderCount = headerCount
                updateStatus(batchSelectedCount = headerCount, batchTargetCount = batchTarget)
            }

            val currentSelected = _status.value.batchSelectedCount
            if (currentSelected >= batchTarget) {
                val deleted = executeBatchDelete(batchTarget)
                if (!deleted) {
                    stop("Could not find Delete button after selecting $currentSelected snaps.")
                    return
                }
                tappedKeys.clear()
                previousHeaderCount = null
                emptyScrolls = 0
                continue
            }

            // Pick next unselected visible tile
            val allTiles = SnapNodeMatchers.findMemoryTiles(nodes, w, h, excludeSelected = false)
            val hasSelectionMeta = SnapNodeMatchers.hasAnySelectionStateMetadata(allTiles)
            val unselectedTiles = if (hasSelectionMeta) {
                allTiles.filter { !SnapNodeMatchers.isNodeMarkedSelected(it) }
            } else {
                allTiles
            }

            val nextTile = unselectedTiles.firstOrNull { tile ->
                tile.bounds.spatialKey() !in tappedKeys
            }

            if (nextTile != null) {
                emptyScrolls = 0
                val nextNum = (currentSelected + 1).coerceAtMost(batchTarget)
                updateStatus(
                    batchSelectedCount = nextNum,
                    currentStep = "Selecting snap $nextNum/$batchTarget..."
                )
                val beforeCount = headerCount
                tapNodeOrCenter(nextTile)
                tappedKeys.add(nextTile.bounds.spatialKey())
                delay(settings.speedPreset.stepDelayMs)

                // Self-correct if Snapchat reports header count decreased (toggled off an already selected snap)
                if (beforeCount != null) {
                    val afterNodes = driver.captureSnapshot()?.flatten().orEmpty()
                    val afterCount = SnapNodeMatchers.parseSelectionCount(afterNodes, h)
                    if (afterCount != null && afterCount < beforeCount) {
                        addLog("Re-tapping toggled tile to keep selection ($afterCount < $beforeCount)")
                        tapNodeOrCenter(nextTile)
                        delay(settings.speedPreset.stepDelayMs)
                    } else if (afterCount != null) {
                        previousHeaderCount = afterCount
                        updateStatus(batchSelectedCount = afterCount)
                    }
                }
                continue
            }

            // All visible tiles in this viewport are selected -> scroll down
            val beforeSignature = buildTileSignature(allTiles)
            updateStatus(currentStep = "Scrolling down for more snaps (${_status.value.batchSelectedCount}/$batchTarget)...")
            val scrollRatio = if (hasSelectionMeta) 0.65f else 0.78f
            scrollGridDown(w, h, ratio = scrollRatio)
            delay(settings.speedPreset.scrollSettleMs)

            val afterNodes = driver.captureSnapshot()?.flatten().orEmpty()
            val afterTiles = SnapNodeMatchers.findMemoryTiles(afterNodes, w, h, excludeSelected = false)
            val afterSignature = buildTileSignature(afterTiles)
            val afterHasUnselected = hasSelectionMeta && afterTiles.any { !SnapNodeMatchers.isNodeMarkedSelected(it) }

            if (afterTiles.isEmpty() || (afterSignature == beforeSignature && !afterHasUnselected)) {
                emptyScrolls++
                addLog("End of grid check ($emptyScrolls/${settings.maxEmptyScrolls})")
            } else {
                emptyScrolls = 0
                tappedKeys.clear()
            }

            if (emptyScrolls >= settings.maxEmptyScrolls) {
                val remaining = _status.value.batchSelectedCount
                if (remaining > 0) {
                    addLog("Reached end of Memories with $remaining selected; deleting final batch.")
                    val deleted = executeBatchDelete(remaining)
                    if (!deleted) {
                        stop("Could not complete final delete for $remaining snaps.")
                        return
                    }
                }
                val total = _status.value.totalMemoriesDeleted
                stop("Completed! Deleted $total Memories across ${_status.value.batchesCompleted} batches.")
                return
            }
        }
    }

    private fun buildTileSignature(tiles: List<UiNodeSnapshot>): String {
        return tiles.joinToString(";") {
            val sel = if (SnapNodeMatchers.isNodeMarkedSelected(it)) "1" else "0"
            "${it.bounds.spatialKey()}:$sel:${it.contentDesc}:${it.text}"
        }
    }

    private suspend fun executeBatchDelete(expectedCount: Int): Boolean {
        updateStatus(currentStep = "Tapping Delete for $expectedCount snaps...")
        addLog("Batch full ($expectedCount); triggering Delete")

        for (attempt in 1..4) {
            waitWhilePaused()
            val nodes = driver.captureSnapshot()?.flatten().orEmpty()
            val h = driver.screenHeight()

            if (!SnapNodeMatchers.isInMemoriesSelectionMode(nodes, h)) {
                val confirmBtn = SnapNodeMatchers.findConfirmDeleteButton(nodes)
                if (confirmBtn != null) {
                    tapNodeOrCenter(confirmBtn)
                    waitAfterDeletion(expectedCount)
                    return true
                }
            }

            val deleteBtn = SnapNodeMatchers.findDeleteActionButton(nodes, h)
            if (deleteBtn != null) {
                addLog("Tapping Delete action (${deleteBtn.combinedLabel})")
                tapNodeOrCenter(deleteBtn)
                delay(settings.speedPreset.scrollSettleMs)
                if (waitAndConfirmDelete(expectedCount, deleteBtn.bounds)) return true
            }

            val moreBtn = SnapNodeMatchers.findMoreActionButton(nodes, h)
            if (moreBtn != null) {
                addLog("Tapping More menu to find Delete")
                tapNodeOrCenter(moreBtn)
                delay(settings.speedPreset.scrollSettleMs)
                val sheetNodes = driver.captureSnapshot()?.flatten().orEmpty()
                val sheetDelete = SnapNodeMatchers.findDeleteActionButton(sheetNodes, h)
                if (sheetDelete != null) {
                    tapNodeOrCenter(sheetDelete)
                    delay(settings.speedPreset.scrollSettleMs)
                    if (waitAndConfirmDelete(expectedCount, sheetDelete.bounds)) return true
                }
            }

            delay(settings.speedPreset.stepDelayMs)
        }
        return false
    }

    private suspend fun waitAndConfirmDelete(expectedCount: Int, triggeredByBounds: NodeBounds): Boolean {
        for (i in 1..6) {
            waitWhilePaused()
            val nodes = driver.captureSnapshot()?.flatten().orEmpty()
            val h = driver.screenHeight()
            val inSelection = SnapNodeMatchers.isInMemoriesSelectionMode(nodes, h)
            val confirmBtn = SnapNodeMatchers.findConfirmDeleteButton(nodes)?.takeIf { candidate ->
                !inSelection || candidate.bounds != triggeredByBounds
            }
            if (confirmBtn != null) {
                updateStatus(currentStep = "Confirming deletion of $expectedCount snaps...")
                addLog("Confirming delete: ${confirmBtn.combinedLabel}")
                tapNodeOrCenter(confirmBtn)
                waitAfterDeletion(expectedCount)
                return true
            }
            delay(settings.speedPreset.stepDelayMs)
        }
        return false
    }

    private suspend fun waitAfterDeletion(deletedCount: Int) {
        updateStatus(currentStep = "Waiting for deletion to finish...")
        val maxWaitLoops = 22
        for (i in 1..maxWaitLoops) {
            waitWhilePaused()
            delay(settings.speedPreset.scrollSettleMs)
            val nodes = driver.captureSnapshot()?.flatten().orEmpty()
            val h = driver.screenHeight()
            if (SnapNodeMatchers.isDeletionInProgress(nodes)) {
                continue
            }
            if (!SnapNodeMatchers.isInMemoriesSelectionMode(nodes, h) &&
                SnapNodeMatchers.findConfirmDeleteButton(nodes) == null
            ) {
                break
            }
        }
        val cur = _status.value
        val newTotal = cur.totalMemoriesDeleted + deletedCount
        val newBatches = cur.batchesCompleted + 1
        updateStatus(
            batchSelectedCount = 0,
            batchesCompleted = newBatches,
            totalMemoriesDeleted = newTotal,
            currentStep = "Deleted batch #$newBatches ($newTotal total). Starting next..."
        )
        addLog("Batch #$newBatches deleted ($deletedCount snaps; total $newTotal)")
        delay(settings.speedPreset.scrollSettleMs)
    }

    // --- Profile / Following / Friends Cleanup Loop ---

    private suspend fun runProfileCleanupLoop() {
        val visitedRows = LinkedHashSet<String>()
        var emptyScrolls = 0
        var insideDetailSteps = 0
        var pendingDetailRemoval = false
        var inFollowingEditSession = false
        var crossRetryAttempt = 0
        var consecutiveCrossMisses = 0

        while (scope.isActive && _status.value.isRunning) {
            waitWhilePaused()
            val root = waitForSnapchatWindow() ?: continue
            val nodes = root.flatten()
            val w = driver.screenWidth()
            val h = driver.screenHeight()
            val target = settings.profileTarget

            // 1. Confirmation dialog takes highest priority
            val confirmBtn = SnapNodeMatchers.findConfirmationAction(nodes, target)
            if (confirmBtn != null) {
                crossRetryAttempt = 0
                consecutiveCrossMisses = 0
                updateStatus(currentStep = "Confirming ${confirmBtn.text.ifBlank { "removal" }}...")
                addLog("Confirming action: ${confirmBtn.combinedLabel}")
                tapNodeOrCenter(confirmBtn)
                delay(settings.speedPreset.scrollSettleMs)

                if (pendingDetailRemoval) {
                    incrementProfileRemoved()
                    pendingDetailRemoval = false
                } else if (insideDetailSteps == 0) {
                    incrementProfileRemoved()
                }
                emptyScrolls = 0

                // If still on a detail sheet after confirming, back out to the list
                val postNodes = driver.captureSnapshot()?.flatten().orEmpty()
                if (insideDetailSteps > 0 || SnapNodeMatchers.isOnProfileDetailSheet(postNodes, h)) {
                    delay(settings.speedPreset.stepDelayMs)
                    val stillDetail = driver.captureSnapshot()?.flatten().orEmpty()
                    if (SnapNodeMatchers.isOnProfileDetailSheet(stillDetail, h)) {
                        addLog("Returning to list")
                        driver.navigateBack()
                        delay(settings.speedPreset.scrollSettleMs)
                    }
                    insideDetailSteps = 0
                }
                continue
            }

            // 1b. If we are in Following Edit mode and accidentally landed in a user's profile,
            // press Back immediately and retry tapping X.
            if (inFollowingEditSession &&
                target != ProfileCleanupTarget.REMOVE_FRIENDS_ONLY &&
                (!SnapNodeMatchers.isOnFollowingListScreen(nodes, h) ||
                    SnapNodeMatchers.isOnProfileDetailSheet(nodes, h))
            ) {
                updateStatus(currentStep = "Opened profile by mistake; pressing Back...")
                addLog("Fallback: left Following Edit screen -> pressing Back")
                driver.navigateBack()
                crossRetryAttempt++
                delay(settings.speedPreset.scrollSettleMs)
                continue
            }

            // 2. If inside a person's profile / bottom sheet, perform unfollow or remove friend
            if (insideDetailSteps > 0 || SnapNodeMatchers.isOnProfileDetailSheet(nodes, h)) {
                val action = SnapNodeMatchers.findProfileActionOnDetailScreen(nodes, h, target)
                when (action) {
                    is ProfileDetailAction.ClickNode -> {
                        insideDetailSteps++
                        if (insideDetailSteps > 6) {
                            addLog("Stuck in profile sheet; navigating back")
                            driver.navigateBack()
                            insideDetailSteps = 0
                            pendingDetailRemoval = false
                            delay(settings.speedPreset.scrollSettleMs)
                        } else {
                            updateStatus(currentStep = action.description)
                            addLog("${action.description}: ${action.node.combinedLabel}")
                            tapNodeOrCenter(action.node)
                            delay(settings.speedPreset.scrollSettleMs)
                        }
                        continue
                    }
                    ProfileDetailAction.AlreadyRemoved -> {
                        addLog("Account already unfollowed/removed; returning to list")
                        if (pendingDetailRemoval) {
                            incrementProfileRemoved()
                            pendingDetailRemoval = false
                        }
                        driver.navigateBack()
                        insideDetailSteps = 0
                        delay(settings.speedPreset.scrollSettleMs)
                        continue
                    }
                    null -> {
                        if (insideDetailSteps > 0) {
                            addLog("No removal option found in sheet; going back")
                            driver.navigateBack()
                            insideDetailSteps = 0
                            pendingDetailRemoval = false
                            delay(settings.speedPreset.scrollSettleMs)
                            continue
                        }
                    }
                }
            }

            // 3. Following list Edit -> X -> Yes flow (e.g., Edit turns Bell icons into X buttons)
            if (target != ProfileCleanupTarget.REMOVE_FRIENDS_ONLY) {
                val onFollowingScreen = SnapNodeMatchers.isOnFollowingListScreen(nodes, h)
                val editBtn = SnapNodeMatchers.findFollowingEditButton(nodes, w, h)
                if (editBtn != null) {
                    inFollowingEditSession = false
                    emptyScrolls = 0
                    updateStatus(currentStep = "Tapping Edit on Following list...")
                    addLog("Tapping Edit button to reveal X controls")
                    tapNodeOrCenter(editBtn)
                    inFollowingEditSession = true
                    delay(settings.speedPreset.scrollSettleMs)
                    continue
                }

                val inEditMode = SnapNodeMatchers.isInFollowingEditMode(nodes, w, h) ||
                    (inFollowingEditSession && onFollowingScreen)
                if (inEditMode) {
                    inFollowingEditSession = true
                    val crossTarget = SnapNodeMatchers.findTopFollowingRemoveCross(nodes, w, h, crossRetryAttempt)
                    if (crossTarget != null) {
                        emptyScrolls = 0
                        when (crossTarget) {
                            is SnapNodeMatchers.FollowCrossTarget.Node -> {
                                updateStatus(currentStep = "Tapping ${crossTarget.label}...")
                                addLog("Following Edit mode: tapping ${crossTarget.label}")
                                tapNodeOrCenter(crossTarget.node)
                            }
                            is SnapNodeMatchers.FollowCrossTarget.TapPoint -> {
                                updateStatus(currentStep = "Tapping ${crossTarget.label}...")
                                addLog("Following Edit mode: tapping ${crossTarget.label} at (${crossTarget.x},${crossTarget.y})")
                                driver.tapAt(crossTarget.x, crossTarget.y)
                            }
                        }
                        delay(settings.speedPreset.scrollSettleMs)

                        // Verify Remove? (Yes) dialog appeared; if not, tapping likely opened the user profile
                        // (which can render over a SurfaceView while Following remains in the background tree).
                        var afterNodes = driver.captureSnapshot()?.flatten().orEmpty()
                        var confirmAppeared = SnapNodeMatchers.findConfirmationAction(afterNodes, target) != null
                        if (!confirmAppeared) {
                            delay(400L)
                            afterNodes = driver.captureSnapshot()?.flatten().orEmpty()
                            confirmAppeared = SnapNodeMatchers.findConfirmationAction(afterNodes, target) != null
                        }

                        if (!confirmAppeared) {
                            consecutiveCrossMisses++
                            crossRetryAttempt++
                            updateStatus(currentStep = "Missed X (profile opened); pressing Back...")
                            addLog("No Remove? dialog after tapping X (attempt $consecutiveCrossMisses); pressing Back")
                            driver.navigateBack()
                            delay(settings.speedPreset.scrollSettleMs)

                            if (consecutiveCrossMisses >= 6) {
                                stop("Could not trigger Remove? dialog after 6 attempts. Check Inspect UI.")
                                return
                            }
                        }
                    } else {
                        emptyScrolls++
                        addLog("No more Following rows visible ($emptyScrolls/${settings.maxEmptyScrolls})")
                        if (emptyScrolls >= settings.maxEmptyScrolls) {
                            val removed = _status.value.totalProfilesRemoved
                            stop("Finished Following list! Removed $removed accounts.")
                            return
                        }
                        delay(settings.speedPreset.stepDelayMs)
                    }
                    continue
                } else if (!onFollowingScreen) {
                    inFollowingEditSession = false
                }
            }

            // 4. Inline "Following" / "Subscribed" pill directly on a list row
            val inlineFollowing = SnapNodeMatchers.findInlineFollowingButton(nodes, w, h, target)
            if (inlineFollowing != null) {
                emptyScrolls = 0
                updateStatus(currentStep = "Unfollowing inline entry...")
                addLog("Tapping inline ${inlineFollowing.combinedLabel} at (${inlineFollowing.bounds.centerX},${inlineFollowing.bounds.centerY})")
                tapNodeOrCenter(inlineFollowing)
                delay(settings.speedPreset.scrollSettleMs)

                // Check if a confirmation dialog appeared; if not, count immediate toggle
                val afterNodes = driver.captureSnapshot()?.flatten().orEmpty()
                val needsConfirm = SnapNodeMatchers.findConfirmationAction(afterNodes, target)
                if (needsConfirm != null) {
                    tapNodeOrCenter(needsConfirm)
                    delay(settings.speedPreset.scrollSettleMs)
                    incrementProfileRemoved()
                } else {
                    incrementProfileRemoved()
                }
                continue
            }

            // 4. If user stopped on main Profile page instead of opening Following/Friends list
            val entry = SnapNodeMatchers.findProfileListEntryOnMainProfile(nodes, h, target)
            if (entry != null) {
                updateStatus(currentStep = "Opening ${entry.text.ifBlank { "list" }}...")
                addLog("Opening profile list: ${entry.combinedLabel}")
                tapNodeOrCenter(entry)
                delay(settings.speedPreset.scrollSettleMs)
                continue
            }

            // 5. Open next person row in the list one-by-one
            val nextRow = SnapNodeMatchers.findNextPersonRow(nodes, w, h, visitedRows)
            if (nextRow != null) {
                emptyScrolls = 0
                visitedRows.add(nextRow.rowKey)
                updateStatus(currentStep = "Opening ${nextRow.displayLabel}...")
                addLog("Opening row: ${nextRow.displayLabel}")
                tapNodeOrCenter(nextRow.node)
                insideDetailSteps = 1
                pendingDetailRemoval = true
                delay(settings.speedPreset.scrollSettleMs)
                continue
            }

            // 6. Scroll down for more rows
            val beforeKeys = nodes
                .filter { it.isVisibleToUser && it.isClickable && it.bounds.width > w * 0.5f }
                .take(10)
                .joinToString("|") { "${it.text}:${it.bounds.top}" }

            updateStatus(currentStep = "Scrolling list for more accounts...")
            scrollGridDown(w, h, ratio = 0.70f)
            delay(settings.speedPreset.scrollSettleMs)

            val afterNodes = driver.captureSnapshot()?.flatten().orEmpty()
            val afterKeys = afterNodes
                .filter { it.isVisibleToUser && it.isClickable && it.bounds.width > w * 0.5f }
                .take(10)
                .joinToString("|") { "${it.text}:${it.bounds.top}" }

            if (afterKeys == beforeKeys || afterKeys.isEmpty()) {
                emptyScrolls++
                addLog("End of list check ($emptyScrolls/${settings.maxEmptyScrolls})")
            } else {
                emptyScrolls = 0
            }

            if (emptyScrolls >= settings.maxEmptyScrolls) {
                val removed = _status.value.totalProfilesRemoved
                stop("Finished list! Unfollowed/removed $removed accounts.")
                return
            }
        }
    }

    private fun incrementProfileRemoved() {
        val cur = _status.value
        val next = cur.totalProfilesRemoved + 1
        updateStatus(
            totalProfilesRemoved = next,
            currentStep = "Removed/unfollowed $next accounts..."
        )
    }

    private suspend fun waitForSnapchatWindow(): UiNodeSnapshot? {
        val snapshot = driver.captureSnapshot()
        if (snapshot == null) {
            updateStatus(currentStep = "Waiting for screen content...")
            delay(600L)
            return null
        }
        val pkg = snapshot.packageName
        if (pkg.isNotEmpty() &&
            pkg != SnapNodeMatchers.SNAPCHAT_PACKAGE &&
            !pkg.startsWith("com.android.systemui") &&
            !pkg.startsWith("com.google.android")
        ) {
            updateStatus(currentStep = "Switch to Snapchat to continue...")
            delay(800L)
            return null
        }
        return snapshot
    }

    private suspend fun waitWhilePaused() {
        while (scope.isActive && _status.value.isRunning && _status.value.isPaused) {
            delay(250L)
        }
    }

    private suspend fun tapNodeOrCenter(node: UiNodeSnapshot) {
        if (node.isClickable && driver.clickNode(node)) return
        driver.tapAt(node.bounds.centerX, node.bounds.centerY)
    }

    private suspend fun longPressNodeOrCenter(node: UiNodeSnapshot) {
        if (node.isLongClickable && driver.longClickNode(node)) return
        driver.longPressAt(node.bounds.centerX, node.bounds.centerY)
    }

    private suspend fun scrollGridDown(screenWidth: Int, screenHeight: Int, ratio: Float) {
        val x = screenWidth / 2
        val startY = (screenHeight * 0.78f).toInt()
        val endY = (startY - screenHeight * ratio * 0.65f).toInt().coerceAtLeast((screenHeight * 0.18f).toInt())
        driver.swipe(x, startY, x, endY, durationMs = 460L)
    }

    private fun updateStatus(
        mode: AutomationMode = _status.value.mode,
        isRunning: Boolean = _status.value.isRunning,
        isPaused: Boolean = _status.value.isPaused,
        batchSelectedCount: Int = _status.value.batchSelectedCount,
        batchTargetCount: Int = _status.value.batchTargetCount,
        batchesCompleted: Int = _status.value.batchesCompleted,
        totalMemoriesDeleted: Int = _status.value.totalMemoriesDeleted,
        totalProfilesRemoved: Int = _status.value.totalProfilesRemoved,
        currentStep: String = _status.value.currentStep
    ) {
        _status.value = _status.value.copy(
            mode = mode,
            isRunning = isRunning,
            isPaused = isPaused,
            batchSelectedCount = batchSelectedCount,
            batchTargetCount = batchTargetCount,
            batchesCompleted = batchesCompleted,
            totalMemoriesDeleted = totalMemoriesDeleted,
            totalProfilesRemoved = totalProfilesRemoved,
            currentStep = currentStep
        )
    }

    private fun addLog(message: String) {
        val current = _status.value
        val updated = (listOf(message) + current.recentLogs).take(30)
        _status.value = current.copy(recentLogs = updated)
    }
}
