package com.snapremover.app.model

data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun spatialKey(bucketPx: Int = 24): String {
        val bx = centerX / bucketPx
        val by = centerY / bucketPx
        return "$bx,$by,${width / bucketPx}x${height / bucketPx}"
    }
}

data class UiNodeSnapshot(
    val nodeId: Int,
    val packageName: String,
    val viewIdResourceName: String,
    val className: String,
    val text: String,
    val contentDesc: String,
    val bounds: NodeBounds,
    val isClickable: Boolean,
    val isLongClickable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isSelected: Boolean,
    val isScrollable: Boolean,
    val isEnabled: Boolean,
    val isVisibleToUser: Boolean,
    val depth: Int,
    val children: List<UiNodeSnapshot> = emptyList()
) {
    val combinedLabel: String
        get() = buildString {
            if (text.isNotBlank()) append(text.trim())
            if (contentDesc.isNotBlank()) {
                if (isNotEmpty()) append(" | ")
                append(contentDesc.trim())
            }
        }

    fun flatten(): List<UiNodeSnapshot> {
        val result = ArrayList<UiNodeSnapshot>(64)
        fun walk(node: UiNodeSnapshot) {
            result.add(node)
            for (child in node.children) {
                walk(child)
            }
        }
        walk(this)
        return result
    }
}
