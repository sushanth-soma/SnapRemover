package com.snapremover.app.engine

import com.snapremover.app.model.NodeBounds
import com.snapremover.app.model.ProfileCleanupTarget
import com.snapremover.app.model.UiNodeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapNodeMatchersTest {

    private var nextId = 1

    private fun node(
        text: String = "",
        desc: String = "",
        className: String = "android.view.View",
        id: String = "",
        bounds: NodeBounds = NodeBounds(0, 0, 100, 100),
        clickable: Boolean = false,
        longClickable: Boolean = false,
        selected: Boolean = false,
        checked: Boolean = false,
        scrollable: Boolean = false,
        depth: Int = 3,
        children: List<UiNodeSnapshot> = emptyList()
    ): UiNodeSnapshot {
        return UiNodeSnapshot(
            nodeId = nextId++,
            packageName = SnapNodeMatchers.SNAPCHAT_PACKAGE,
            viewIdResourceName = id,
            className = className,
            text = text,
            contentDesc = desc,
            bounds = bounds,
            isClickable = clickable,
            isLongClickable = longClickable,
            isCheckable = false,
            isChecked = checked,
            isSelected = selected,
            isScrollable = scrollable,
            isEnabled = true,
            isVisibleToUser = true,
            depth = depth,
            children = children
        )
    }

    @Test
    fun parseSelectionCount_handlesFormatsAndIgnoresNoise() {
        val h = 2400
        assertEquals(42, SnapNodeMatchers.parseSelectionCount(listOf(node(text = "42", bounds = NodeBounds(100, 120, 200, 180))), h))
        assertEquals(100, SnapNodeMatchers.parseSelectionCount(listOf(node(text = "100 selected", bounds = NodeBounds(100, 120, 350, 180))), h))
        assertEquals(17, SnapNodeMatchers.parseSelectionCount(listOf(node(text = "17/100", bounds = NodeBounds(100, 120, 260, 180))), h))
        assertNull(SnapNodeMatchers.parseSelectionCount(listOf(node(text = "10:30", bounds = NodeBounds(40, 20, 140, 60))), h))
        assertNull(SnapNodeMatchers.parseSelectionCount(listOf(node(text = "2026", bounds = NodeBounds(40, 120, 180, 180))), h))
    }

    @Test
    fun findMemoryTiles_dedupsWrappers_excludesHeadersAndSelected() {
        val w = 1080
        val h = 2400

        val dateHeader = node(
            text = "December 2026",
            className = "android.widget.TextView",
            bounds = NodeBounds(24, 380, 900, 440)
        )
        // Tile 1: clickable wrapper + inner ImageView at same spot
        val innerImg1 = node(
            className = "android.widget.ImageView",
            bounds = NodeBounds(12, 460, 352, 920),
            depth = 5
        )
        val tile1 = node(
            className = "android.widget.FrameLayout",
            bounds = NodeBounds(10, 458, 354, 922),
            clickable = true,
            longClickable = true,
            depth = 4,
            children = listOf(innerImg1)
        )
        // Tile 2: already selected
        val tile2 = node(
            className = "android.widget.FrameLayout",
            bounds = NodeBounds(364, 458, 710, 922),
            clickable = true,
            selected = true
        )
        // Tile 3: unselected in column 3
        val tile3 = node(
            className = "android.widget.FrameLayout",
            bounds = NodeBounds(720, 458, 1068, 922),
            clickable = true
        )
        // Bottom bar button should be ignored
        val bottomDelete = node(
            text = "Delete",
            bounds = NodeBounds(400, 2180, 680, 2300),
            clickable = true
        )

        val nodes = listOf(dateHeader, tile3, innerImg1, tile1, tile2, bottomDelete)
        val found = SnapNodeMatchers.findMemoryTiles(nodes, w, h, excludeSelected = true)

        assertEquals(2, found.size)
        assertEquals(tile1.nodeId, found[0].nodeId)
        assertEquals(tile3.nodeId, found[1].nodeId)
    }

    @Test
    fun findConfirmDeleteButton_neverPicksCancelOrBlock() {
        val nodes = listOf(
            node(text = "Cancel", className = "android.widget.Button", bounds = NodeBounds(100, 1400, 480, 1520), clickable = true),
            node(text = "Delete Snaps", className = "android.widget.Button", bounds = NodeBounds(540, 1400, 980, 1520), clickable = true)
        )
        val confirm = SnapNodeMatchers.findConfirmDeleteButton(nodes)
        assertNotNull(confirm)
        assertEquals("Delete Snaps", confirm!!.text)
    }

    @Test
    fun findInlineFollowingButton_skipsTopTitleAndPicksRowPill() {
        val w = 1080
        val h = 2400
        val topHeader = node(text = "Following", bounds = NodeBounds(400, 120, 680, 200), clickable = true)
        val rowPill = node(text = "Following", bounds = NodeBounds(760, 520, 1020, 610), clickable = true)

        val found = SnapNodeMatchers.findInlineFollowingButton(
            listOf(topHeader, rowPill),
            w,
            h,
            ProfileCleanupTarget.BOTH
        )
        assertNotNull(found)
        assertEquals(rowPill.nodeId, found!!.nodeId)
    }

    @Test
    fun findNextPersonRow_skipsQuickAddAndVisited() {
        val w = 1080
        val h = 2400

        val quickAddRow = node(
            bounds = NodeBounds(0, 420, 1080, 600),
            clickable = true,
            children = listOf(
                node(text = "Stranger One", bounds = NodeBounds(180, 440, 600, 500)),
                node(text = "Add", bounds = NodeBounds(800, 450, 1020, 540), clickable = true)
            )
        )
        val friendRow1 = node(
            bounds = NodeBounds(0, 610, 1080, 790),
            clickable = true,
            children = listOf(
                node(text = "Alice", bounds = NodeBounds(180, 630, 600, 690)),
                node(text = "alice_snap", bounds = NodeBounds(180, 700, 600, 750))
            )
        )
        val friendRow2 = node(
            bounds = NodeBounds(0, 800, 1080, 980),
            clickable = true,
            children = listOf(
                node(text = "Bob", bounds = NodeBounds(180, 820, 600, 880)),
                node(text = "bob_snap", bounds = NodeBounds(180, 890, 600, 940))
            )
        )

        val allNodes = listOf(quickAddRow, friendRow1, friendRow2).flatMap { it.flatten() }
        val firstPick = SnapNodeMatchers.findNextPersonRow(allNodes, w, h, emptySet())
        assertNotNull(firstPick)
        assertEquals("Alice", firstPick!!.displayLabel)

        val secondPick = SnapNodeMatchers.findNextPersonRow(allNodes, w, h, setOf(firstPick.rowKey))
        assertNotNull(secondPick)
        assertEquals("Bob", secondPick!!.displayLabel)
    }

    @Test
    fun findProfileActionOnDetailScreen_prefersManageFriendshipAndNeverBlocks() {
        val h = 2400
        val nodes = listOf(
            node(text = "Block", bounds = NodeBounds(100, 1200, 980, 1320), clickable = true),
            node(text = "Manage Friendship", bounds = NodeBounds(100, 1350, 980, 1470), clickable = true)
        )
        val action = SnapNodeMatchers.findProfileActionOnDetailScreen(nodes, h, ProfileCleanupTarget.BOTH)
        assertTrue(action is ProfileDetailAction.ClickNode)
        assertEquals("Manage Friendship", (action as ProfileDetailAction.ClickNode).node.text)
    }

    @Test
    fun followingEditFlow_detectsEditDoneAndTopRowCrossAndYesConfirm() {
        val w = 1080
        val h = 2400

        // Screen 1: Following with Edit button
        val editBtn = node(text = "Edit", bounds = NodeBounds(940, 110, 1050, 175), clickable = true)
        val screen1 = listOf(
            node(text = "Following", bounds = NodeBounds(420, 110, 660, 175)),
            node(text = "Manage accounts followed and notifications", bounds = NodeBounds(240, 185, 840, 230)),
            editBtn
        )
        assertNotNull(SnapNodeMatchers.findFollowingEditButton(screen1, w, h))

        // Screen 2: Following in Edit mode ("Done" + X icons on each row)
        val doneBtn = node(text = "Done", bounds = NodeBounds(930, 110, 1055, 175), clickable = true)
        val topCross = node(className = "android.widget.ImageView", bounds = NodeBounds(950, 275, 1030, 355), clickable = true)
        val secondCross = node(className = "android.widget.ImageView", bounds = NodeBounds(950, 445, 1030, 525), clickable = true)
        val screen2 = listOf(
            node(text = "Following", bounds = NodeBounds(420, 110, 660, 175)),
            node(text = "Manage accounts followed and notifications", bounds = NodeBounds(240, 185, 840, 230)),
            doneBtn,
            topCross,
            secondCross
        )
        assertTrue(SnapNodeMatchers.isInFollowingEditMode(screen2, w, h))
        val picked = SnapNodeMatchers.findTopFollowingRemoveCross(screen2, w, h)
        assertTrue(picked is SnapNodeMatchers.FollowCrossTarget.Node)
        assertEquals(topCross.nodeId, (picked as SnapNodeMatchers.FollowCrossTarget.Node).node.nodeId)

        // Screen 3: Remove? Yes / Cancel popup
        val screen3 = listOf(
            node(text = "Remove?", bounds = NodeBounds(400, 950, 680, 1020)),
            node(text = "Yes", className = "android.widget.TextView", bounds = NodeBounds(250, 1200, 830, 1320), clickable = true),
            node(text = "Cancel", className = "android.widget.TextView", bounds = NodeBounds(250, 1360, 830, 1460), clickable = true)
        )
        val confirm = SnapNodeMatchers.findConfirmationAction(screen3, ProfileCleanupTarget.BOTH)
        assertNotNull(confirm)
        assertEquals("Yes", confirm!!.text)
    }

    @Test
    fun followingEditFlow_customDrawnCrossPicksRow0AtHeaderBottomAndTargetsUnderDone() {
        val w = 1080
        val h = 2400

        val doneBtn = node(text = "Done", bounds = NodeBounds(969, 113, 1061, 171), clickable = true)
        val subtitle = node(
            text = "Manage accounts followed and notifications",
            bounds = NodeBounds(9, 184, 1071, 224)
        )
        val row0 = node(
            className = "android.view.View",
            bounds = NodeBounds(37, 224, 1043, 378),
            clickable = true,
            children = listOf(node(text = "Anshu Mishra", bounds = NodeBounds(200, 270, 432, 332)))
        )
        val row1 = node(
            className = "android.view.View",
            bounds = NodeBounds(37, 380, 1043, 534),
            clickable = true,
            children = listOf(node(text = "Ash", bounds = NodeBounds(200, 426, 264, 488)))
        )

        val nodes = listOf(
            node(text = "Following", bounds = NodeBounds(94, 100, 1005, 184)),
            doneBtn,
            subtitle,
            row0,
            row1
        ).flatMap { it.flatten() }

        val target = SnapNodeMatchers.findTopFollowingRemoveCross(nodes, w, h, retryAttempt = 0)
        assertTrue(target is SnapNodeMatchers.FollowCrossTarget.TapPoint)
        val tap = target as SnapNodeMatchers.FollowCrossTarget.TapPoint
        assertTrue(tap.label.contains("Anshu Mishra"))
        assertEquals(301, tap.y)
        assertTrue("Expected tap.x >= 980 under Done, got ${tap.x}", tap.x in 980..1020)
    }
}
