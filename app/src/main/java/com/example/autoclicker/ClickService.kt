package com.example.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.Toast
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors

class ClickService : AccessibilityService() {

    companion object {
        var instance: ClickService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private val backgroundThread = Executors.newSingleThreadExecutor()

    private var running = false    // manual mode (red circle) is clicking
    private var aiRunning = false  // AI agent is running

    // time between manual taps in milliseconds. MainActivity can change it.
    var intervalMs = 1000L

    // AI agent settings
    private val maxSteps = 250                 // the AI stops after this many actions
    private val stepDelayMs = 1500L           // wait between AI steps (1000 = 1 second)
    private val history = ArrayList<String>() // what the AI has done so far
    private var stepCount = 0

    private lateinit var windowManager: WindowManager
    private var targetView: View? = null
    private var targetParams: WindowManager.LayoutParams? = null
    private var controlButton: Button? = null
    private var aiButton: Button? = null

    private val targetSize = 120
    private val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    // ---------- manual mode: tap under the red circle ----------

    private val tapLoop = object : Runnable {
        override fun run() {
            if (!running) return
            val v = targetView
            if (v != null) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                tap(loc[0] + v.width / 2f, loc[1] + v.height / 2f)
            }
            handler.postDelayed(this, intervalMs)
        }
    }

    fun startClicking() {
        if (running || targetView == null) return
        if (aiRunning) stopAi()
        running = true
        controlButton?.text = "STOP"
        setTargetTouchable(false)
        handler.post(tapLoop)
    }

    fun stopClicking() {
        running = false
        handler.removeCallbacks(tapLoop)
        controlButton?.text = "START"
        if (!aiRunning) setTargetTouchable(true)
    }

    // ---------- AI agent: screenshot -> ask AI -> do the action -> repeat ----------

    private val aiStep = Runnable {
        if (aiRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) captureAndAsk()
    }

    // Called by the "Run command" button in the app
    fun runTask() {
        showOverlay()
        stopClicking()
        performGlobalAction(GLOBAL_ACTION_HOME) // start from the home screen
        handler.postDelayed({ startAi() }, 1500)
    }

    fun startAi() {
        if (aiRunning || targetView == null) return
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val key = prefs.getString("api_key", "") ?: ""
        val task = prefs.getString("task", "") ?: ""
        if (key.isBlank() || task.isBlank()) {
            toast("Enter and save your API key and command in the app first", true)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            toast("AI mode needs Android 11 or newer", true)
            return
        }
        if (running) stopClicking()
        history.clear()
        stepCount = 0
        aiRunning = true
        aiButton?.text = "AI STOP"
        setOverlayVisible(true)
        setTargetTouchable(false)
        toast("AI started")
        handler.post(aiStep)
    }

    fun stopAi() {
        aiRunning = false
        handler.removeCallbacks(aiStep)
        aiButton?.text = "AI START"
        setOverlayVisible(true)
        if (!running) setTargetTouchable(true)
    }

    private fun scheduleNextAi() {
        if (aiRunning) handler.postDelayed(aiStep, stepDelayMs)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun captureAndAsk() {
        // hide our own buttons so they are not in the screenshot
        setOverlayVisible(false)
        handler.postDelayed({
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    setOverlayVisible(true)
                    val hardware = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    val bitmap = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                    result.hardwareBuffer.close()
                    if (bitmap == null) {
                        scheduleNextAi()
                        return
                    }
                    val prefs = getSharedPreferences("settings", MODE_PRIVATE)
                    val key = prefs.getString("api_key", "") ?: ""
                    val model = prefs.getString("model", "") ?: ""
                    val task = prefs.getString("task", "") ?: ""
                    val pastActions = history.toList()
                    // the network call must not run on the main thread
                    backgroundThread.execute {
                        val action = AiHelper.nextAction(key, model, bitmap, task, pastActions)
                        handler.post {
                            if (!aiRunning) return@post
                            if (action == null) {
                                toast(AiHelper.lastError, true)
                                stopAi() // stop on errors so it does not waste requests
                            } else {
                                handleAction(action, bitmap.width, bitmap.height)
                            }
                        }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    setOverlayVisible(true)
                    toast("Screenshot failed (code $errorCode)")
                    scheduleNextAi()
                }
            })
        }, 150)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun handleAction(a: AiHelper.Action, w: Int, h: Int) {
        stepCount++
        when (a.action) {
            "done" -> {
                toast("Done: ${a.reason}", true)
                stopAi()
                return
            }
            "ask_user" -> {
                toast("I need you: ${a.reason}", true)
                stopAi()
                return
            }
        }
        val ok = perform(a, w, h)
        val detail = when (a.action) {
            "tap" -> "tap (${a.x.toInt()},${a.y.toInt()})"
            "swipe" -> "swipe (${a.x.toInt()},${a.y.toInt()}) to (${a.x2.toInt()},${a.y2.toInt()})"
            "type" -> "type \"${a.text}\""
            "open_app" -> "open_app ${a.app}"
            else -> a.action
        }
        history.add("$stepCount. $detail - ${a.reason}" + if (!ok) " (FAILED)" else "")
        toast("Step $stepCount: $detail")
        if (stepCount >= maxSteps) {
            toast("Stopped after $maxSteps steps", true)
            stopAi()
            return
        }
        scheduleNextAi()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun perform(a: AiHelper.Action, w: Int, h: Int): Boolean {
        // the AI uses a 0..1000 scale; convert it to real screen pixels
        fun px(v: Float) = v / 1000f * w
        fun py(v: Float) = v / 1000f * h
        return when (a.action) {
            "tap" -> {
                tap(px(a.x), py(a.y))
                true
            }
            "swipe" -> {
                swipe(px(a.x), py(a.y), px(a.x2), py(a.y2))
                true
            }
            "type" -> typeText(a.text)
            "enter" -> pressEnter()
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "open_app" -> openApp(a.app)
            "wait" -> true
            else -> false
        }
    }

    private fun typeText(text: String): Boolean {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun pressEnter(): Boolean {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    private fun openApp(name: String): Boolean {
        if (name.isBlank()) return false
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
        val match = apps.firstOrNull { it.loadLabel(pm).toString().equals(name, true) }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().contains(name, true) }
            ?: return false
        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return true
    }

    // ---------- floating controls ----------

    private fun setOverlayVisible(visible: Boolean) {
        val state = if (visible) View.VISIBLE else View.INVISIBLE
        // the red circle is only shown in manual mode
        targetView?.visibility = if (visible && !aiRunning) View.VISIBLE else View.INVISIBLE
        controlButton?.visibility = state
        aiButton?.visibility = state
    }

    fun showOverlay() {
        if (targetView != null) return
        val type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

        // red circle (manual mode: drag it where you want to tap)
        val target = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(120, 255, 0, 0))
                setStroke(6, Color.WHITE)
            }
        }
        val tp = WindowManager.LayoutParams(
            targetSize, targetSize, type, baseFlags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels / 2 - targetSize / 2
            y = resources.displayMetrics.heightPixels / 2 - targetSize / 2
        }
        target.setOnTouchListener(object : View.OnTouchListener {
            var startX = 0
            var startY = 0
            var touchX = 0f
            var touchY = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = tp.x
                        startY = tp.y
                        touchX = e.rawX
                        touchY = e.rawY
                    }
                    MotionEvent.ACTION_MOVE -> {
                        tp.x = startX + (e.rawX - touchX).toInt()
                        tp.y = startY + (e.rawY - touchY).toInt()
                        windowManager.updateViewLayout(v, tp)
                    }
                }
                return true
            }
        })

        // START / STOP button (manual mode)
        val button = Button(this).apply {
            text = "START"
            setOnClickListener { if (running) stopClicking() else startClicking() }
        }
        val bp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type, baseFlags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 300
        }

        // AI START / AI STOP button (runs your saved command)
        val ai = Button(this).apply {
            text = "AI START"
            setOnClickListener { if (aiRunning) stopAi() else startAi() }
        }
        val ap = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type, baseFlags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 480
        }

        windowManager.addView(target, tp)
        windowManager.addView(button, bp)
        windowManager.addView(ai, ap)
        targetView = target
        targetParams = tp
        controlButton = button
        aiButton = ai
    }

    fun hideOverlay() {
        stopClicking()
        stopAi()
        targetView?.let { windowManager.removeView(it) }
        controlButton?.let { windowManager.removeView(it) }
        aiButton?.let { windowManager.removeView(it) }
        targetView = null
        targetParams = null
        controlButton = null
        aiButton = null
    }

    private fun setTargetTouchable(touchable: Boolean) {
        val v = targetView ?: return
        val p = targetParams ?: return
        p.flags = if (touchable) baseFlags
        else baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        windowManager.updateViewLayout(v, p)
    }

    // ---------- helpers ----------

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 300)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun toast(message: String, long: Boolean = false) {
        Toast.makeText(
            this, message,
            if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        ).show()
    }

    // ---------- service lifecycle ----------

    override fun onServiceConnected() {
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        hideOverlay()
        instance = null
        return super.onUnbind(intent)
    }
}