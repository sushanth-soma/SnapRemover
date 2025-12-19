package com.snapremover.app.engine

import com.snapremover.app.model.NodeBounds
import com.snapremover.app.model.ProfileCleanupTarget
import com.snapremover.app.model.UiNodeSnapshot
import kotlin.math.abs

object SnapNodeMatchers {

    const val SNAPCHAT_PACKAGE = "com.snapchat.android"

    private val SELECTION_COUNT_REGEX = Regex("""^(?:selected\s*[:\-]?\s*)?(\d{1,3})(?:\s*/\s*100)?(?:\s*selected)?$""", RegexOption.IGNORE_CASE)

    private val NON_TILE_LABELS = setOf(
        "snaps", "camera roll", "stories", "my eyes only", "dreams",
        "flashbacks", "favorites", "all", "select", "cancel", "delete",
        "export", "send", "more", "search", "memories", "create", "back"
    )

    private val SECTION_HEADER_LABELS = setOf(
        "following", "followers", "my friends", "friends", "quick add",
        "add friends", "find friends", "suggested", "suggestions",
        "best friends", "recents", "search", "subscriptions", "discover"
    )

    private val DANGEROUS_BUTTON_LABELS = setOf(
        "block", "report", "cancel", "keep", "don't", "no", "nevermind"
    )

    fun parseSelectionCount(nodes: List<UiNodeSnapshot>, screenHeight: Int): Int? {
        val topLimit = (screenHeight * 0.24f).toInt()
        for (node in nodes) {
            if (!node.isVisibleToUser) continue
            if (node.bounds.top > topLimit) continue
            val candidates = listOf(node.text.trim(), node.contentDesc.trim())
            for (raw in candidates) {
                if (raw.isEmpty() || raw.contains(':') || raw.length > 24) continue
                val match = SELECTION_COUNT_REGEX.matchEntire(raw) ?: continue
                val value = match.groupValues[1].toIntOrNull() ?: continue
                if (value in 1..100) return value
            }
        }
        return null
    }

    fun isInMemoriesSelectionMode(nodes: List<UiNodeSnapshot>, screenHeight: Int): Boolean {
        if (parseSelectionCount(nodes, screenHeight) != null) return true
        if (findDeleteActionButton(nodes, screenHeight) != null) return true
        val topLimit = (screenHeight * 0.22f).toInt()
        return nodes.any { node ->
            node.isVisibleToUser &&
                node.bounds.top <= topLimit &&
                (node.text.equals("Cancel", ignoreCase = true) ||
                    node.text.equals("Select All", ignoreCase = true) ||
                    node.text.equals("Deselect All", ignoreCase = true) ||
                    node.contentDesc.contains("deselect", ignoreCase = true))
        }
    }

    fun findSelectButton(nodes: List<UiNodeSnapshot>, screenHeight: Int): UiNodeSnapshot? {
        val topLimit = (screenHeight * 0.25f).toInt()
        return nodes.firstOrNull { node ->
            node.isVisibleToUser &&
                node.isEnabled &&
                node.bounds.top <= topLimit &&
                (node.isClickable || node.className.contains("Button") || node.className.contains("ImageView")) &&
                (node.text.equals("Select", ignoreCase = true) ||
                    node.contentDesc.equals("Select", ignoreCase = true) ||
                    node.contentDesc.contains("select snaps", ignoreCase = true) ||
                    node.contentDesc.contains("select memories", ignoreCase = true) ||
                    node.viewIdResourceName.contains("select_button", ignoreCase = true) ||
                    node.viewIdResourceName.contains("multiselect", ignoreCase = true))
        }
    }

    fun isNodeMarkedSelected(node: UiNodeSnapshot): Boolean {
        if (node.isSelected || node.isChecked) return true
        val labels = listOf(node.text, node.contentDesc)
        for (label in labels) {
            val lower = label.lowercase()
            if (lower.contains("selected") && !lower.contains("not selected") && !lower.contains("unselected")) {
                return true
            }
        }
        return node.children.any { isNodeMarkedSelected(it) }
    }

    fun hasAnySelectionStateMetadata(tiles: List<UiNodeSnapshot>): Boolean {
        return tiles.any { isNodeMarkedSelected(it) }
    }

    fun findMemoryTiles(
        nodes: List<UiNodeSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        excludeSelected: Boolean = true
    ): List<UiNodeSnapshot> {
        if (screenWidth <= 0 || screenHeight <= 0) return emptyList()

        val minTop = (screenHeight * 0.13f).toInt()
        val maxBottom = (screenHeight * 0.88f).toInt()
        val minSize = (screenWidth * 0.15f).toInt().coerceAtLeast(80)
        val maxWidth = (screenWidth * 0.48f).toInt()
        val maxHeight = (screenHeight * 0.50f).toInt()

        val candidates = nodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled || node.bounds.isEmpty) return@filter false
            if (node.isScrollable) return@filter false
            val b = node.bounds
            if (b.top < minTop || b.bottom > maxBottom) return@filter false
            if (b.width < minSize || b.width > maxWidth) return@filter false
            if (b.height < minSize || b.height > maxHeight) return@filter false

            val label = node.text.trim().lowercase()
            val desc = node.contentDesc.trim().lowercase()
            if (label in NON_TILE_LABELS || desc in NON_TILE_LABELS) return@filter false
            if (node.className.endsWith("TextView") && label.isNotEmpty() && !node.isClickable && !node.isLongClickable) {
                return@filter false
            }

            val interactiveOrGridChild = node.isClickable ||
                node.isLongClickable ||
                node.isCheckable ||
                node.className.contains("ImageView") ||
                node.viewIdResourceName.contains("thumbnail", ignoreCase = true) ||
                node.viewIdResourceName.contains("memory", ignoreCase = true) ||
                node.viewIdResourceName.contains("snap", ignoreCase = true)

            if (!interactiveOrGridChild) return@filter false
            if (excludeSelected && isNodeMarkedSelected(node)) return@filter false
            true
        }

        // Deduplicate overlapping nodes (e.g., FrameLayout wrapper + inner ImageView).
        // Prefer clickable/long-clickable wrappers over non-clickable inner views.
        val sortedByPriority = candidates.sortedWith(
            compareByDescending<UiNodeSnapshot> { it.isClickable || it.isLongClickable }
                .thenBy { it.depth }
        )

        val deduped = ArrayList<UiNodeSnapshot>()
        for (candidate in sortedByPriority) {
            val overlaps = deduped.any { existing ->
                abs(existing.bounds.centerX - candidate.bounds.centerX) < 35 &&
                    abs(existing.bounds.centerY - candidate.bounds.centerY) < 35
            }
            if (!overlaps) {
                deduped.add(candidate)
            }
        }

        val rowBucket = (minSize / 2).coerceAtLeast(36)
        return deduped.sortedWith(
            compareBy<UiNodeSnapshot> { it.bounds.centerY / rowBucket }
                .thenBy { it.bounds.centerX }
        )
    }

    fun findDeleteActionButton(nodes: List<UiNodeSnapshot>, screenHeight: Int): UiNodeSnapshot? {
        val bottomThreshold = (screenHeight * 0.65f).toInt()
        val exactMatch = nodes.firstOrNull { node ->
            node.isVisibleToUser &&
                node.isEnabled &&
                node.bounds.top >= bottomThreshold &&
                matchesDeleteLabel(node)
        }
        if (exactMatch != null) return exactMatch

        // Also check popup/menu options anywhere on screen when Delete is in a sheet
        return nodes.firstOrNull { node ->
            node.isVisibleToUser &&
                node.isEnabled &&
                (node.isClickable || node.className.contains("TextView") || node.className.contains("Button")) &&
                (node.text.equals("Delete Snap", ignoreCase = true) ||
                    node.text.equals("Delete Snaps", ignoreCase = true) ||
                    node.text.equals("Delete Memory", ignoreCase = true) ||
                    node.text.equals("Delete Memories", ignoreCase = true) ||
                    node.text.equals("Move to Trash", ignoreCase = true))
        }
    }

    fun findMoreActionButton(nodes: List<UiNodeSnapshot>, screenHeight: Int): UiNodeSnapshot? {
        val bottomThreshold = (screenHeight * 0.72f).toInt()
        return nodes.firstOrNull { node ->
            node.isVisibleToUser &&
                node.isEnabled &&
                node.bounds.top >= bottomThreshold &&
                (node.isClickable || node.className.contains("Button") || node.className.contains("ImageView")) &&
                (node.text.equals("More", ignoreCase = true) ||
                    node.contentDesc.equals("More", ignoreCase = true) ||
                    node.contentDesc.contains("more options", ignoreCase = true) ||
                    node.viewIdResourceName.contains("more", ignoreCase = true))
        }
    }

    fun findConfirmDeleteButton(nodes: List<UiNodeSnapshot>): UiNodeSnapshot? {
        val confirmLabels = listOf(
            "delete snap", "delete snaps", "delete memories", "delete memory",
            "delete", "confirm", "yes, delete", "yes", "remove"
        )
        for (target in confirmLabels) {
            val match = nodes.firstOrNull { node ->
                if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
                val t = node.text.trim().lowercase()
                val d = node.contentDesc.trim().lowercase()
                if (t in DANGEROUS_BUTTON_LABELS || d in DANGEROUS_BUTTON_LABELS) return@firstOrNull false
                val isButtonLike = node.isClickable || node.className.contains("Button") || node.className.contains("TextView")
                isButtonLike && (t == target || d == target)
            }
            if (match != null) return match
        }
        return null
    }

    fun isDeletionInProgress(nodes: List<UiNodeSnapshot>): Boolean {
        return nodes.any { node ->
            if (!node.isVisibleToUser) return@any false
            val t = node.text.lowercase()
            val d = node.contentDesc.lowercase()
            t.contains("deleting") || d.contains("deleting") ||
                (node.className.contains("ProgressBar") && node.bounds.width > 20)
        }
    }

    fun findScrollableContainer(nodes: List<UiNodeSnapshot>): UiNodeSnapshot? {
        return nodes
            .filter { it.isVisibleToUser && it.isScrollable && !it.bounds.isEmpty }
            .maxByOrNull { it.bounds.width.toLong() * it.bounds.height.toLong() }
    }

    // --- Profile / Following / Friends Matchers ---

    fun findConfirmationAction(
        nodes: List<UiNodeSnapshot>,
        target: ProfileCleanupTarget
    ): UiNodeSnapshot? {
        val preferredLabels = buildList {
            if (target != ProfileCleanupTarget.REMOVE_FRIENDS_ONLY) {
                add("unfollow")
                add("unsubscribe")
            }
            if (target != ProfileCleanupTarget.UNFOLLOW_ONLY) {
                add("remove")
            }
            add("confirm")
            add("yes")
        }

        for (label in preferredLabels) {
            val match = nodes.firstOrNull { node ->
                if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
                val t = node.text.trim().lowercase()
                val d = node.contentDesc.trim().lowercase()
                if (t in DANGEROUS_BUTTON_LABELS || d in DANGEROUS_BUTTON_LABELS) return@firstOrNull false
                (node.isClickable || node.className.contains("Button") || node.className.contains("TextView")) &&
                    (t == label || d == label)
            }
            if (match != null) return match
        }
        return null
    }

    fun findManageFriendshipButton(nodes: List<UiNodeSnapshot>): UiNodeSnapshot? {
        return nodes.firstOrNull { node ->
            if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
            val t = node.text.trim().lowercase()
            val d = node.contentDesc.trim().lowercase()
            t == "manage friendship" || d == "manage friendship" ||
                t == "friendship settings" || d == "friendship settings"
        }
    }

    fun isOnFollowingListScreen(nodes: List<UiNodeSnapshot>, screenHeight: Int): Boolean {
        val topLimit = (screenHeight * 0.22f).toInt()
        val hasTitle = nodes.any { node ->
            node.isVisibleToUser &&
                node.bounds.top <= topLimit &&
                (node.text.equals("Following", ignoreCase = true) ||
                    node.contentDesc.equals("Following", ignoreCase = true))
        }
        val hasSubtitle = nodes.any { node ->
            node.isVisibleToUser &&
                node.bounds.top <= topLimit &&
                node.text.contains("Manage accounts followed", ignoreCase = true)
        }
        val hasRemovedBanner = nodes.any { node ->
            node.isVisibleToUser &&
                node.bounds.top <= topLimit &&
                node.text.contains("You've removed", ignoreCase = true)
        }
        return hasTitle || hasSubtitle || hasRemovedBanner
    }

    fun findFollowingEditButton(
        nodes: List<UiNodeSnapshot>,
        screenWidth: Int,
        screenHeight: Int
    ): UiNodeSnapshot? {
        if (!isOnFollowingListScreen(nodes, screenHeight)) return null
        val topLimit = (screenHeight * 0.16f).toInt()
        val minLeft = (screenWidth * 0.62f).toInt()
        return nodes.firstOrNull { node ->
            node.isVisibleToUser &&
                node.isEnabled &&
                node.bounds.top <= topLimit &&
                node.bounds.centerX >= minLeft &&
                (node.text.equals("Edit", ignoreCase = true) ||
                    node.contentDesc.equals("Edit", ignoreCase = true))
        }
    }

    fun isInFollowingEditMode(
        nodes: List<UiNodeSnapshot>,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        if (!isOnFollowingListScreen(nodes, screenHeight)) return false
        val topLimit = (screenHeight * 0.18f).toInt()
        val minLeft = (screenWidth * 0.62f).toInt()
        val hasDone = nodes.any { node ->
            node.isVisibleToUser &&
                node.bounds.top <= topLimit &&
                node.bounds.centerX >= minLeft &&
                (node.text.equals("Done", ignoreCase = true) ||
                    node.contentDesc.equals("Done", ignoreCase = true))
        }
        if (hasDone) return true

        // While the purple "You've removed <name>" banner covers "Following" & "Done",
        // "Edit" is still absent and the banner or subtitle remains visible.
        val hasEdit = findFollowingEditButton(nodes, screenWidth, screenHeight) != null
        if (hasEdit) return false
        return nodes.any { node ->
            node.isVisibleToUser &&
                node.bounds.top <= (screenHeight * 0.22f).toInt() &&
                node.text.contains("You've removed", ignoreCase = true)
        }
    }

    sealed class FollowCrossTarget {
        data class Node(val node: UiNodeSnapshot, val label: String) : FollowCrossTarget()
        data class TapPoint(val x: Int, val y: Int, val label: String) : FollowCrossTarget()
    }

    fun findTopFollowingRemoveCross(
        nodes: List<UiNodeSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        retryAttempt: Int = 0
    ): FollowCrossTarget? {
        val topHeaderLimit = (screenHeight * 0.18f).toInt()
        val headerBottom = nodes
            .filter { node ->
                node.isVisibleToUser &&
                    node.bounds.top <= topHeaderLimit &&
                    (node.text.equals("Done", ignoreCase = true) ||
                        node.text.equals("Following", ignoreCase = true) ||
                        node.text.contains("Manage accounts followed", ignoreCase = true) ||
                        node.text.contains("You've removed", ignoreCase = true))
            }
            .maxOfOrNull { it.bounds.bottom } ?: (screenHeight * 0.105f).toInt()

        val doneNode = nodes.firstOrNull { node ->
            node.isVisibleToUser &&
                node.bounds.top <= topHeaderLimit &&
                node.bounds.centerX >= (screenWidth * 0.62f).toInt() &&
                (node.text.equals("Done", ignoreCase = true) ||
                    node.contentDesc.equals("Done", ignoreCase = true))
        }

        // Row 0 often starts right at headerBottom (e.g., headerBottom=224, row0.top=224),
        // so filter by centerY > headerBottom + 20 instead of top > headerBottom.
        val minCenterY = maxOf((screenHeight * 0.105f).toInt(), headerBottom + 20)
        val maxBottom = (screenHeight * 0.94f).toInt()
        val minCenterX = (screenWidth * 0.78f).toInt()
        val maxIconWidth = (screenWidth * 0.25f).toInt()

        // Pass A: Explicit remove/cross/close icon node on the right side of a row
        val explicitIcon = nodes
            .filter { node ->
                if (!node.isVisibleToUser || !node.isEnabled || node.bounds.isEmpty) return@filter false
                val b = node.bounds
                if (b.centerY < minCenterY || b.bottom > maxBottom || b.centerX < minCenterX) return@filter false
                if (b.width > maxIconWidth || b.height > 220) return@filter false
                val t = node.text.trim().lowercase()
                val d = node.contentDesc.trim().lowercase()
                val id = node.viewIdResourceName.lowercase()
                val matchesHint = t == "x" || t == "×" || t == "✕" ||
                    d.contains("remove") || d.contains("delete") || d.contains("close") ||
                    d.contains("cross") || d.contains("unfollow") || d.contains("dismiss") ||
                    id.contains("remove") || id.contains("delete") || id.contains("close") || id.contains("cross")
                matchesHint && (node.isClickable || node.className.contains("Image") || node.className.contains("Button"))
            }
            .minByOrNull { it.bounds.top }

        if (explicitIcon != null) {
            return FollowCrossTarget.Node(explicitIcon, explicitIcon.combinedLabel.ifBlank { "cross icon" })
        }

        // Pass B: Topmost clickable small icon on the right edge (even if desc/id are obfuscated)
        val genericRightIcon = nodes
            .filter { node ->
                if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable || node.bounds.isEmpty) return@filter false
                val b = node.bounds
                b.centerY >= minCenterY &&
                    b.bottom <= maxBottom &&
                    b.centerX >= (screenWidth * 0.80f).toInt() &&
                    b.width in 24..maxIconWidth &&
                    b.height in 24..200
            }
            .minByOrNull { it.bounds.top }

        if (genericRightIcon != null) {
            return FollowCrossTarget.Node(genericRightIcon, "top-right X button")
        }

        // Pass C: Find topmost person row directly (including row 0 starting at headerBottom)
        // and tap its rightmost child or the exact X coordinate under Done.
        val topRow = nodes
            .filter { node ->
                if (!node.isVisibleToUser || !node.isEnabled || node.isScrollable || node.bounds.isEmpty) return@filter false
                val b = node.bounds
                if (b.centerY < minCenterY || b.bottom > maxBottom) return@filter false
                if (b.width < (screenWidth * 0.60f).toInt() || b.height !in 75..240) return@filter false
                val labels = extractReadableLabels(node)
                if (labels.isEmpty()) return@filter false
                val lowerPrimary = labels.first().lowercase()
                lowerPrimary !in SECTION_HEADER_LABELS &&
                    !lowerPrimary.startsWith("search") &&
                    !lowerPrimary.startsWith("add ")
            }
            .sortedWith(compareBy<UiNodeSnapshot> { it.bounds.top }.thenByDescending { it.isClickable })
            .firstOrNull()
            ?.let { PersonRowMatch(it, "row", extractReadableLabels(it).firstOrNull().orEmpty()) }

        if (topRow != null) {
            val rightChild = topRow.node.flatten()
                .filter { child ->
                    child.isVisibleToUser &&
                        !child.bounds.isEmpty &&
                        child.bounds.centerX >= (screenWidth * 0.80f).toInt() &&
                        child.bounds.width <= maxIconWidth
                }
                .maxByOrNull { it.depth }

            val label = topRow.displayLabel.ifBlank { "top entry" }
            return if (rightChild != null) {
                FollowCrossTarget.Node(rightChild, "X for $label")
            } else {
                val minX = (topRow.node.bounds.right - (screenWidth * 0.068f).toInt())
                    .coerceAtLeast((screenWidth * 0.89f).toInt())
                val maxX = (topRow.node.bounds.right - (screenWidth * 0.022f).toInt())
                    .coerceAtMost(screenWidth - 16)
                val baseX = if (doneNode != null) {
                    ((doneNode.bounds.left + doneNode.bounds.centerX) / 2).coerceIn(minX, maxX)
                } else {
                    (topRow.node.bounds.right - (screenWidth * 0.046f).toInt()).coerceIn(minX, maxX)
                }
                val nudge = when (retryAttempt % 4) {
                    1 -> 14
                    2 -> -16
                    3 -> 26
                    else -> 0
                }
                val tapX = (baseX + nudge).coerceIn(minX, maxX)
                FollowCrossTarget.TapPoint(tapX, topRow.node.bounds.centerY, "X for $label")
            }
        }

        return null
    }

    fun findInlineFollowingButton(
        nodes: List<UiNodeSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        target: ProfileCleanupTarget
    ): UiNodeSnapshot? {
        if (target == ProfileCleanupTarget.REMOVE_FRIENDS_ONLY) return null
        val minTop = (screenHeight * 0.14f).toInt()
        val maxBottom = (screenHeight * 0.90f).toInt()
        val minLeft = (screenWidth * 0.50f).toInt()

        return nodes.firstOrNull { node ->
            if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
            val b = node.bounds
            if (b.top < minTop || b.bottom > maxBottom || b.centerX < minLeft) return@firstOrNull false
            val t = node.text.trim().lowercase()
            val d = node.contentDesc.trim().lowercase()
            val matches = t == "following" || t == "subscribed" ||
                d == "following" || d == "subscribed"
            matches && (node.isClickable || node.className.contains("Button") || node.className.contains("TextView"))
        }
    }

    fun findProfileActionOnDetailScreen(
        nodes: List<UiNodeSnapshot>,
        screenHeight: Int,
        target: ProfileCleanupTarget
    ): ProfileDetailAction? {
        // 1. Direct confirmation button ("Unfollow", "Remove Friend", "Remove")
        findConfirmationAction(nodes, target)?.let {
            return ProfileDetailAction.ClickNode(it, "Confirming removal")
        }

        // 2. "Manage Friendship" or "Remove Friend" row/option inside profile sheet
        if (target != ProfileCleanupTarget.UNFOLLOW_ONLY) {
            val removeFriendBtn = nodes.firstOrNull { node ->
                if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
                val t = node.text.trim().lowercase()
                val d = node.contentDesc.trim().lowercase()
                t == "remove friend" || d == "remove friend"
            }
            if (removeFriendBtn != null) {
                return ProfileDetailAction.ClickNode(removeFriendBtn, "Tapping Remove Friend")
            }
            findManageFriendshipButton(nodes)?.let {
                return ProfileDetailAction.ClickNode(it, "Opening Manage Friendship")
            }
        }

        // 3. "Following" / "Subscribed" toggle button on profile sheet
        if (target != ProfileCleanupTarget.REMOVE_FRIENDS_ONLY) {
            val followingBtn = nodes.firstOrNull { node ->
                if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
                if (node.bounds.top < (screenHeight * 0.10f).toInt()) return@firstOrNull false
                val t = node.text.trim().lowercase()
                val d = node.contentDesc.trim().lowercase()
                (t == "following" || t == "subscribed" || d == "following" || d == "subscribed") &&
                    (node.isClickable || node.className.contains("Button") || node.className.contains("TextView"))
            }
            if (followingBtn != null) {
                return ProfileDetailAction.ClickNode(followingBtn, "Tapping Following")
            }
        }

        // 4. Already unfollowed/removed? (shows "Follow", "Subscribe", "Add", "Add Friend")
        val alreadyRemoved = nodes.any { node ->
            if (!node.isVisibleToUser) return@any false
            if (node.bounds.top < (screenHeight * 0.14f).toInt()) return@any false
            val t = node.text.trim().lowercase()
            t == "follow" || t == "subscribe" || t == "add friend" || t == "+ add"
        }
        if (alreadyRemoved) {
            return ProfileDetailAction.AlreadyRemoved
        }

        // 5. Overflow / 3-dots menu on friend profile sheet (only when Remove Friend is possible)
        if (target != ProfileCleanupTarget.UNFOLLOW_ONLY) {
            val overflow = nodes.firstOrNull { node ->
                if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
                val b = node.bounds
                if (b.top > (screenHeight * 0.35f).toInt()) return@firstOrNull false
                val d = node.contentDesc.trim().lowercase()
                val id = node.viewIdResourceName.lowercase()
                (node.isClickable || node.className.contains("ImageView") || node.className.contains("Button")) &&
                    (d == "more" || d == "menu" || d == "options" || d == "settings" ||
                        d.contains("more options") || id.contains("action_menu") || id.contains("more_button"))
            }
            if (overflow != null) {
                return ProfileDetailAction.ClickNode(overflow, "Opening profile options menu")
            }
        }

        return null
    }

    fun isOnProfileDetailSheet(nodes: List<UiNodeSnapshot>, screenHeight: Int): Boolean {
        val hasProfileHints = nodes.any { node ->
            if (!node.isVisibleToUser) return@any false
            val t = node.text.trim().lowercase()
            val d = node.contentDesc.trim().lowercase()
            t == "manage friendship" || t == "remove friend" || t == "unfollow" ||
                t == "snap score" || t == "chat" || t == "send snap" ||
                d.contains("manage friendship") || d.contains("snapcode")
        }
        if (hasProfileHints) return true

        // Or top-bar has a Follow/Following button on a detail page (and no multi-row list)
        val hasDetailTopArea = nodes.any { node ->
            node.isVisibleToUser &&
                node.bounds.top > (screenHeight * 0.15f).toInt() &&
                (node.text.equals("Follow", ignoreCase = true) ||
                    node.text.equals("Subscribed", ignoreCase = true))
        }
        return hasDetailTopArea
    }

    fun findProfileListEntryOnMainProfile(
        nodes: List<UiNodeSnapshot>,
        screenHeight: Int,
        target: ProfileCleanupTarget
    ): UiNodeSnapshot? {
        // Only click "Following" / "My Friends" if we look like we are on the user's main Profile screen
        val looksLikeMainProfile = nodes.any {
            it.isVisibleToUser && (it.text.contains("My Friends", ignoreCase = true) ||
                it.text.contains("Add Friends", ignoreCase = true) ||
                it.text.contains("Public Profile", ignoreCase = true) ||
                it.text.contains("My Stories", ignoreCase = true))
        }
        if (!looksLikeMainProfile) return null

        val targets = buildList {
            if (target != ProfileCleanupTarget.REMOVE_FRIENDS_ONLY) {
                add("following")
                add("subscriptions")
            }
            if (target != ProfileCleanupTarget.UNFOLLOW_ONLY) {
                add("my friends")
            }
        }
        for (label in targets) {
            val match = nodes.firstOrNull { node ->
                if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
                if (node.bounds.top < (screenHeight * 0.12f).toInt()) return@firstOrNull false
                val t = node.text.trim().lowercase()
                val d = node.contentDesc.trim().lowercase()
                (t == label || d == label || t.startsWith("$label ")) &&
                    (node.isClickable || node.depth > 2)
            }
            if (match != null) return match
        }
        return null
    }

    data class PersonRowMatch(
        val node: UiNodeSnapshot,
        val rowKey: String,
        val displayLabel: String
    )

    fun findNextPersonRow(
        nodes: List<UiNodeSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        visitedRowKeys: Set<String>
    ): PersonRowMatch? {
        val minTop = (screenHeight * 0.15f).toInt()
        val maxBottom = (screenHeight * 0.90f).toInt()
        val minWidth = (screenWidth * 0.55f).toInt()
        val minHeight = 75
        val maxHeight = (screenHeight * 0.18f).toInt().coerceAtLeast(220)

        val candidates = nodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable) return@filter false
            if (node.isScrollable) return@filter false
            val b = node.bounds
            if (b.top < minTop || b.bottom > maxBottom) return@filter false
            if (b.width < minWidth || b.height < minHeight || b.height > maxHeight) return@filter false
            true
        }.sortedBy { it.bounds.top }

        for (row in candidates) {
            val rowLabels = extractReadableLabels(row)
            if (rowLabels.isEmpty()) continue
            val primary = rowLabels.first()
            val lowerPrimary = primary.lowercase()
            if (lowerPrimary in SECTION_HEADER_LABELS) continue
            if (lowerPrimary.startsWith("search") || lowerPrimary.startsWith("add ")) continue

            // Skip rows that clearly belong to Quick Add / Suggestions (have an "Add" button inside)
            val hasAddPill = row.flatten().any { child ->
                val t = child.text.trim().lowercase()
                t == "add" || t == "+ add" || t == "follow"
            }
            val hasFollowingOrFriendHint = row.flatten().any { child ->
                val t = child.text.trim().lowercase()
                t == "following" || t == "subscribed" || t == "added" || t == "friends"
            }
            if (hasAddPill && !hasFollowingOrFriendHint) continue

            val key = rowLabels.take(2).joinToString("|").lowercase()
            if (key in visitedRowKeys) continue

            return PersonRowMatch(
                node = row,
                rowKey = key,
                displayLabel = primary
            )
        }
        return null
    }

    private fun extractReadableLabels(root: UiNodeSnapshot): List<String> {
        val labels = LinkedHashSet<String>()
        for (node in root.flatten()) {
            val t = node.text.trim()
            if (t.isNotEmpty() && t.length <= 60) {
                val lower = t.lowercase()
                if (lower != "following" && lower != "subscribed" && lower != "follow" && lower != "add") {
                    labels.add(t)
                }
            }
        }
        if (labels.isEmpty()) {
            val desc = root.contentDesc.trim()
            if (desc.isNotEmpty()) labels.add(desc.take(60))
        }
        return labels.toList()
    }

    private fun matchesDeleteLabel(node: UiNodeSnapshot): Boolean {
        val t = node.text.trim().lowercase()
        val d = node.contentDesc.trim().lowercase()
        val id = node.viewIdResourceName.lowercase()
        return t == "delete" || t == "delete snap" || t == "delete snaps" ||
            d == "delete" || d.contains("delete") || d.contains("trash") ||
            id.contains("delete") || id.contains("trash")
    }

    fun formatTreeDump(nodes: List<UiNodeSnapshot>, maxLines: Int = 45): String {
        return nodes
            .filter { it.isVisibleToUser && (it.text.isNotBlank() || it.contentDesc.isNotBlank() || it.isClickable || it.isLongClickable) }
            .take(maxLines)
            .joinToString("\n") { n ->
                val flags = buildString {
                    if (n.isClickable) append("C")
                    if (n.isLongClickable) append("L")
                    if (n.isSelected || n.isChecked) append("S")
                    if (n.isScrollable) append("Sc")
                }
                val idShort = n.viewIdResourceName.substringAfterLast('/')
                "[$flags] ${n.className.substringAfterLast('.')} id=$idShort text='${n.text}' desc='${n.contentDesc}' (${n.bounds.left},${n.bounds.top}-${n.bounds.right},${n.bounds.bottom})"
            }
    }
}

sealed class ProfileDetailAction {
    data class ClickNode(val node: UiNodeSnapshot, val description: String) : ProfileDetailAction()
    data object AlreadyRemoved : ProfileDetailAction()
}
