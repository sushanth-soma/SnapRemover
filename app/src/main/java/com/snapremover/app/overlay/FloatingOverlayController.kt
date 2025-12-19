package com.snapremover.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.snapremover.app.R
import com.snapremover.app.model.AutomationMode
import com.snapremover.app.model.AutomationStatus
import kotlin.math.abs

class FloatingOverlayController(
    private val context: Context,
    private val onStartMemories: () -> Unit,
    private val onStartProfile: () -> Unit,
    private val onTogglePause: () -> Unit,
    private val onStop: () -> Unit,
    private val onInspectUi: () -> Unit,
    private val onResetStats: () -> Unit,
    private val onCloseOverlay: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isCompact = false

    private var compactPill: LinearLayout? = null
    private var expandedCard: LinearLayout? = null
    private var pillLabel: TextView? = null
    private var btnPillStop: TextView? = null
    private var tvCounters: TextView? = null
    private var tvStep: TextView? = null
    private var idleControls: LinearLayout? = null
    private var runningControls: LinearLayout? = null
    private var btnStartMemories: TextView? = null
    private var btnPauseResume: TextView? = null

    val isShowing: Boolean
        get() = rootView != null

    @SuppressLint("InflateParams")
    fun show() {
        if (rootView != null) return

        val view = LayoutInflater.from(context).inflate(R.layout.overlay_panel, null, false)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 180
        }

        bindViews(view, params)
        windowManager.addView(view, params)
        rootView = view
        layoutParams = params
    }

    fun hide() {
        val view = rootView ?: return
        runCatching { windowManager.removeView(view) }
        rootView = null
        layoutParams = null
    }

    fun render(status: AutomationStatus) {
        val view = rootView ?: return
        view.post {
            val batchLabel = "Delete Memories (${status.batchTargetCount}/batch)"
            btnStartMemories?.text = batchLabel

            tvCounters?.text = when (status.mode) {
                AutomationMode.DELETE_MEMORIES ->
                    "Batch ${status.batchSelectedCount}/${status.batchTargetCount} • Deleted ${status.totalMemoriesDeleted} (${status.batchesCompleted} batches)"
                AutomationMode.CLEAN_PROFILE ->
                    "Removed/Unfollowed: ${status.totalProfilesRemoved}"
                AutomationMode.IDLE ->
                    "Deleted ${status.totalMemoriesDeleted} • Removed ${status.totalProfilesRemoved}"
            }

            tvStep?.text = status.currentStep

            idleControls?.visibility = if (status.isRunning) View.GONE else View.VISIBLE
            runningControls?.visibility = if (status.isRunning) View.VISIBLE else View.GONE
            btnPauseResume?.text = if (status.isPaused) "Resume" else "Pause"

            pillLabel?.text = when {
                status.isRunning && status.mode == AutomationMode.DELETE_MEMORIES ->
                    "Snap ${status.batchSelectedCount}/${status.batchTargetCount} (${status.totalMemoriesDeleted})"
                status.isRunning && status.mode == AutomationMode.CLEAN_PROFILE ->
                    "Unfollow: ${status.totalProfilesRemoved}"
                else -> "SnapRemover"
            }
            btnPillStop?.visibility = if (status.isRunning) View.VISIBLE else View.GONE
        }
    }

    private fun bindViews(view: View, params: WindowManager.LayoutParams) {
        compactPill = view.findViewById(R.id.compactPill)
        expandedCard = view.findViewById(R.id.expandedCard)
        pillLabel = view.findViewById(R.id.pillLabel)
        btnPillStop = view.findViewById(R.id.btnPillStop)
        tvCounters = view.findViewById(R.id.tvOverlayCounters)
        tvStep = view.findViewById(R.id.tvOverlayStep)
        idleControls = view.findViewById(R.id.idleControls)
        runningControls = view.findViewById(R.id.runningControls)
        btnStartMemories = view.findViewById(R.id.btnStartMemories)
        btnPauseResume = view.findViewById(R.id.btnPauseResume)

        val dragHeader: View = view.findViewById(R.id.dragHeader)
        attachDragListener(dragHeader, params, onTap = null)
        compactPill?.let { pill ->
            attachDragListener(pill, params, onTap = { setCompactMode(false) })
        }

        view.findViewById<View>(R.id.btnMinimize).setOnClickListener { setCompactMode(true) }
        view.findViewById<View>(R.id.btnCloseOverlay).setOnClickListener {
            onStop()
            onCloseOverlay()
        }
        btnStartMemories?.setOnClickListener { onStartMemories() }
        view.findViewById<View>(R.id.btnStartProfile).setOnClickListener { onStartProfile() }
        btnPauseResume?.setOnClickListener { onTogglePause() }
        view.findViewById<View>(R.id.btnStop).setOnClickListener { onStop() }
        btnPillStop?.setOnClickListener { onStop() }
        view.findViewById<View>(R.id.btnInspectUi).setOnClickListener {
            onInspectUi()
            Toast.makeText(context, "UI captured to SnapRemover log", Toast.LENGTH_SHORT).show()
        }
        view.findViewById<View>(R.id.btnResetCount).setOnClickListener { onResetStats() }

        setCompactMode(isCompact)
    }

    private fun setCompactMode(compact: Boolean) {
        isCompact = compact
        compactPill?.visibility = if (compact) View.VISIBLE else View.GONE
        expandedCard?.visibility = if (compact) View.GONE else View.VISIBLE
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        target: View,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)?
    ) {
        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var moved = false

        target.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    rootView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        onTap?.invoke()
                    }
                    true
                }
                else -> false
            }
        }
    }
}
