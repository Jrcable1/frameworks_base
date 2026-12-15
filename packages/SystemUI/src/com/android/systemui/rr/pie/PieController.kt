/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * Pie extensions adapted from Austin Young’s seventeen-alt fork (d4c28164fc40).
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.pie

import android.app.StatusBarManager
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.ActivityTaskManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManagerGlobal
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.provider.MediaStore
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManagerGlobal
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import com.android.systemui.shared.system.ActivityManagerWrapper
import com.android.systemui.shared.system.InputChannelCompat
import com.android.systemui.shared.system.InputMonitorCompat
import com.android.systemui.statusbar.policy.FlashlightController
import com.android.systemui.statusbar.policy.BluetoothController
import com.android.systemui.statusbar.policy.RotationLockController
import com.android.systemui.statusbar.policy.ZenModeController
import com.android.systemui.qs.tiles.dialog.WifiStateWorker
import com.android.systemui.statusbar.policy.KeyguardStateController
import javax.inject.Inject
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pie controls: hold still on the lower part of a screen edge and a pie of shortcuts opens
 * around the thumb. Slide to a slice and let go. A quick swipe from the edge still goes back,
 * because the pie only takes the touch after a short hold.
 */
@SysUISingleton
class PieController
@Inject
constructor(
    private val context: Context,
    private val keyguardStateController: KeyguardStateController,
    private val flashlightController: FlashlightController,
    private val bluetoothController: BluetoothController,
    private val rotationLockController: RotationLockController,
    private val zenModeController: ZenModeController,
    private val wifiStateWorker: WifiStateWorker,
    private val activityStarter: ActivityStarter,
) : CoreStartable {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var windowContext: Context
    private lateinit var windowManager: WindowManager
    private var monitor: InputMonitorCompat? = null
    private var receiver: InputChannelCompat.InputEventReceiver? = null
    private var view: PieView? = null

    private var enabled = false
    private var edges = EDGES_BOTH
    private var zone = ZONE_LOWER
    private var items = DEFAULT_ITEMS
    private var apps = emptyList<String>()
    private var appsEnabled = false
    private var appsMode = 0
    private var appsLimit = 6
    private var recentBottomUp = false
    private var gestureGeneration = 0
    private val appExecutor = Executors.newSingleThreadExecutor()
    private var iconsForGesture: Map<String, Drawable>? = null
    private var pendingAppOpen = false
    private var appIconPack: String? = null
    private val iconPack = PieIconPack(context)
    private var style = STYLE_NEON
    private var surfaceStyle = 0
    private var firstColor = 0xff6200ee.toInt()
    private var secondColor = 0xff0000ff.toInt()
    private var glowIntensity = 60
    private var neonTransparency = 78
    private var holdDuration = 250L
    private var edgeWidth = 16f
    private var movementTolerance = 100
    private var showClock = true
    private var clockPill = false
    private var ringSpacing = 0
    private var size = 100

    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val open = Runnable { openPie() }
    private val prepareApps = Runnable { if (tracking) prefetchApps() }
    private val openWithoutApps = Runnable {
        if (tracking && pendingAppOpen && view == null) {
            iconsForGesture = emptyMap()
            openPie()
        }
    }

    override fun start() {
        val display = context.getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)
        windowContext = context.createWindowContext(
            display, WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL, null
        )
        windowManager = windowContext.getSystemService(WindowManager::class.java)
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = readSettings()
        }
        for (key in KEYS) {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(key), false, observer, UserHandle.USER_ALL
            )
        }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                closePie(run = false)
                readSettings()
            }
        }, IntentFilter(Intent.ACTION_USER_SWITCHED), Context.RECEIVER_EXPORTED)
        readSettings()
    }

    private fun readSettings() {
        if (tracking) closePie(run = false)
        val resolver = context.contentResolver
        fun int(key: String, def: Int) =
            Settings.System.getIntForUser(resolver, key, def, UserHandle.USER_CURRENT)
        enabled = int(KEY_ENABLED, 0) == 1
        edges = int(KEY_EDGES, EDGES_BOTH)
        zone = int(KEY_ZONE, ZONE_LOWER)
        style = int(KEY_STYLE, STYLE_NEON).coerceIn(STYLE_NEON, STYLE_DUAL_COLOR)
        surfaceStyle = if (style == STYLE_CLASSIC) int(KEY_SURFACE_STYLE, 0).coerceIn(0, 7) else 0
        firstColor = int(KEY_FIRST_COLOR, 0xff6200ee.toInt())
        secondColor = int(KEY_SECOND_COLOR, 0xff0000ff.toInt())
        glowIntensity = int(KEY_GLOW_INTENSITY, 60).coerceIn(0, 100)
        neonTransparency = int(KEY_NEON_TRANSPARENCY, 78).coerceIn(0, 100)
        holdDuration = int(KEY_HOLD, 250).coerceIn(150, 1000).toLong()
        edgeWidth = int(KEY_EDGE_WIDTH, 16).coerceIn(8, 32).toFloat()
        movementTolerance = int(KEY_TOLERANCE, 100).coerceIn(50, 200)
        showClock = int(KEY_CLOCK, 1) == 1
        clockPill = int(KEY_CLOCK_PILL, 0) == 1
        ringSpacing = int(KEY_RING_SPACING, 0).coerceIn(0, 12)
        size = int(KEY_SIZE, 100).coerceIn(60, 150)
        items = Settings.System.getStringForUser(resolver, KEY_ITEMS, UserHandle.USER_CURRENT)
            ?: DEFAULT_ITEMS
        appsEnabled = int(KEY_APPS_ENABLED, 0) == 1
        appsMode = int(KEY_APPS_MODE, 0).coerceIn(0, 1)
        appsLimit = int(KEY_APPS_LIMIT, 6).coerceIn(6, MAX_APPS)
        recentBottomUp = int(KEY_RECENT_ORDER, 0) == 1
        apps = (Settings.System.getStringForUser(resolver, KEY_APPS, UserHandle.USER_CURRENT) ?: "")
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_APPS)
        appIconPack = Settings.System.getStringForUser(resolver, KEY_APP_ICON_PACK, UserHandle.USER_CURRENT)
        if (enabled && monitor == null) {
            try {
                val inputMonitor = InputMonitorCompat(TAG, Display.DEFAULT_DISPLAY)
                monitor = inputMonitor
                receiver = inputMonitor.getInputReceiver(
                    Looper.getMainLooper(), Choreographer.getInstance()
                ) { event -> onInputEvent(event) }
            } catch (e: RuntimeException) {
                receiver?.dispose()
                monitor?.dispose()
                receiver = null
                monitor = null
                Log.e(TAG, "Unable to start Pie input monitoring", e)
            }
        } else if (!enabled && monitor != null) {
            receiver?.dispose()
            monitor?.dispose()
            receiver = null
            monitor = null
            closePie(run = false)
        }
    }

    private fun inZone(x: Float, y: Float): Boolean {
        val metrics = windowContext.resources.displayMetrics
        val edge = edgeWidth * metrics.density
        val left = x <= edge && edges != EDGES_RIGHT
        val right = x >= metrics.widthPixels - edge && edges != EDGES_LEFT
        if (!left && !right) return false
        val h = metrics.heightPixels.toFloat()
        return when (zone) {
            ZONE_MIDDLE -> y in h / 3f..h * 2f / 3f
            ZONE_WHOLE -> true
            else -> y >= h * 2f / 3f
        }
    }

    private fun onInputEvent(event: InputEvent) {
        if (event !is MotionEvent || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (keyguardStateController.isShowing || !inZone(event.rawX, event.rawY)) return
                if (tracking) closePie(run = false)
                gestureGeneration++
                downX = event.rawX
                downY = event.rawY
                tracking = true
                iconsForGesture = null
                pendingAppOpen = false
                if (appsEnabled && (appsMode == 1 || apps.isNotEmpty())) {
                    // Skip package work for quick back swipes.
                    handler.postDelayed(prepareApps, 60L)
                }
                handler.postDelayed(open, holdDuration)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return
                val fan = view
                if (fan == null) {
                    if (hypot(event.rawX - downX, event.rawY - downY) > slop * movementTolerance / 100f) {
                        closePie(run = false)
                    }
                } else if (fan.select(event.rawX, event.rawY)) {
                    fan.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                }
            }
            MotionEvent.ACTION_UP -> closePie(run = true)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> closePie(run = false)
        }
    }

    private fun openPie() {
        if (!tracking || !enabled || keyguardStateController.isShowing) return
        val slices = items.split(',').map { it.trim() }.filter { it in ACTIONS }
            .distinct().take(9).ifEmpty { DEFAULT_ITEMS.split(',') }
        if (appsEnabled && (appsMode == 1 || apps.isNotEmpty()) && iconsForGesture == null) {
            // Slow task queries or icon packs must never block the navigation rings.
            pendingAppOpen = true
            handler.postDelayed(openWithoutApps, 120L)
            return
        }
        pendingAppOpen = false
        handler.removeCallbacks(openWithoutApps)
        showPie(slices, iconsForGesture.orEmpty(), if (appsMode == 1) recentBottomUp else null)
    }

    private fun prefetchApps() {
        val generation = gestureGeneration
        val userId = ActivityManager.getCurrentUser()
        val limit = appsLimit
        val pack = appIconPack
        val recent = appsMode == 1
        val shortcuts = apps.take(limit)
        appExecutor.execute {
            val icons = runCatching {
                if (recent) {
                    loadRecentIcons(userId, limit, pack)
                } else {
                    val owner = context.createContextAsUser(UserHandle.of(userId), 0)
                    shortcuts.associate { pkg -> APP_PREFIX + pkg to loadAppIcon(owner, pkg, pack) }
                }
            }.getOrElse { error ->
                Log.w(TAG, "Unable to prepare Pie apps", error)
                emptyMap()
            }
            handler.post {
                if (tracking && enabled && !keyguardStateController.isShowing &&
                    view == null && gestureGeneration == generation &&
                    ActivityManager.getCurrentUser() == userId && appsEnabled) {
                    iconsForGesture = icons
                    if (pendingAppOpen) openPie()
                }
            }
        }
    }

    private fun loadAppIcon(userContext: Context?, pkg: String, pack: String?): Drawable =
        runCatching {
            if (userContext == null) context.packageManager.defaultActivityIcon else
                synchronized(iconPack) { iconPack.icon(pack, userContext, pkg) }
                    ?: userContext.packageManager.getApplicationIcon(pkg)
        }.getOrElse { error ->
            Log.w(TAG, "Unable to load Pie app icon for $pkg", error)
            context.packageManager.defaultActivityIcon
        }

    private fun loadRecentIcons(userId: Int, limit: Int, pack: String?): Map<String, Drawable> {
        val userContext = runCatching {
            context.createContextAsUser(UserHandle.of(userId), 0)
        }.getOrNull() ?: return emptyMap()
        val home = userContext.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
        )?.activityInfo?.packageName
        val result = linkedMapOf<String, Drawable>()
        val seen = mutableSetOf<String>()
        try {
            val tasks = ActivityTaskManager.getInstance().getRecentTasks(
                100, ActivityManager.RECENT_IGNORE_UNAVAILABLE, userId)
            for (task in tasks) {
                if (task.userId != userId || task.taskId < 0) continue
                val pkg = task.baseIntent?.component?.packageName
                    ?: task.baseActivity?.packageName ?: continue
                if (pkg == context.packageName || pkg == home || !seen.add(pkg)) continue
                // Keep the launcher target in case the task disappears during the gesture.
                result["$RECENT_PREFIX$userId:${task.taskId}:$pkg"] =
                    loadAppIcon(userContext, pkg, pack)
                if (result.size >= limit) break
            }
        } catch (error: Exception) {
            Log.w(TAG, "Unable to load recent apps for Pie", error)
        }
        return result
    }

    private fun showPie(slices: List<String>, appIcons: Map<String, Drawable>, bottomUp: Boolean?) {
        if (!tracking || !enabled || keyguardStateController.isShowing || view != null) return
        val pie = PieView(windowContext, slices, appIcons, bottomUp, downX, downY, style, surfaceStyle,
            firstColor, secondColor, glowIntensity, neonTransparency, showClock, clockPill,
            ringSpacing, size / 100f)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        )
        lp.setFitInsetsTypes(0)
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        lp.setTrustedOverlay()
        lp.title = "RRPie"
        try {
            windowManager.addView(pie, lp)
        } catch (e: RuntimeException) {
            return
        }
        view = pie
        monitor?.pilferPointers()
        pie.post { pie.performHapticFeedback(HapticFeedbackConstants.GESTURE_START) }
    }

    private fun closePie(run: Boolean) {
        tracking = false
        gestureGeneration++
        iconsForGesture = null
        pendingAppOpen = false
        handler.removeCallbacks(open)
        handler.removeCallbacks(prepareApps)
        handler.removeCallbacks(openWithoutApps)
        val pie = view ?: return
        view = null
        val slice = pie.selectedSlice()
        try {
            windowManager.removeView(pie)
        } catch (e: RuntimeException) {
            // Already gone.
        }
        if (run && slice != null && enabled && !keyguardStateController.isShowing) run(slice)
    }

    private fun launchPackage(pkg: String) {
        val userContext = currentUserContext() ?: return
        val intent = runCatching {
            userContext.packageManager.getLaunchIntentForPackage(pkg)
        }.getOrNull() ?: return
        activityStarter.postStartActivityDismissingKeyguard(
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0
        )
    }

    private fun launchRecent(slice: String) {
        val parts = slice.removePrefix(RECENT_PREFIX).split(':', limit = 3)
        if (parts.size != 3 || parts[2].isBlank()) return
        val userId = parts[0].toIntOrNull() ?: return
        val taskId = parts[1].toIntOrNull() ?: return
        if (taskId < 0 || userId != ActivityManager.getCurrentUser()) return

        // Recents can restore a task whose activities are no longer running.
        // The binder call is synchronous, so keep it off the input thread.
        appExecutor.execute {
            if (ActivityManager.getCurrentUser() != userId) return@execute
            val tasks = ActivityManagerWrapper.getInstance()
            // Match Spin Recents: selecting the foreground task just closes Pie.
            val top = runCatching { tasks.getRunningTask() }.getOrNull()
            if (top?.taskId == taskId && top.isVisible) return@execute
            val options = ActivityOptions.makeBasic().apply {
                launchDisplayId = Display.DEFAULT_DISPLAY
            }
            if (!tasks.startActivityFromRecents(taskId, options)) {
                Log.w(TAG, "Could not restore Pie task $taskId, trying launcher intent")
                handler.post {
                    if (enabled && !keyguardStateController.isShowing &&
                        ActivityManager.getCurrentUser() == userId) {
                        launchPackage(parts[2])
                    }
                }
            }
        }
    }

    private fun run(slice: String) {
        if (slice.startsWith(RECENT_PREFIX)) {
            launchRecent(slice)
            return
        }
        if (slice.startsWith(APP_PREFIX)) {
            launchPackage(slice.removePrefix(APP_PREFIX))
            return
        }
        when (slice) {
            BACK -> key(KeyEvent.KEYCODE_BACK)
            HOME -> key(KeyEvent.KEYCODE_HOME)
            RECENTS -> key(KeyEvent.KEYCODE_APP_SWITCH)
            NOTIFICATIONS -> context.getSystemService(StatusBarManager::class.java)
                ?.expandNotificationsPanel()
            FLASHLIGHT -> flashlightController.setFlashlight(!flashlightController.isEnabled)
            WIFI -> runCatching { wifiStateWorker.setWifiEnabled(!wifiStateWorker.isWifiEnabled) }
                .onFailure { Log.w(TAG, "Unable to toggle Wi-Fi", it) }
            BLUETOOTH -> runCatching { bluetoothController.setBluetoothEnabled(!bluetoothController.isBluetoothEnabled) }
                .onFailure { Log.w(TAG, "Unable to toggle Bluetooth", it) }
            ROTATION -> runCatching { rotationLockController.setRotationLocked(!rotationLockController.isRotationLocked, TAG) }
                .onFailure { Log.w(TAG, "Unable to toggle rotation lock", it) }
            DND -> runCatching {
                val next = if (zenModeController.zen == Settings.Global.ZEN_MODE_OFF)
                    Settings.Global.ZEN_MODE_IMPORTANT_INTERRUPTIONS else Settings.Global.ZEN_MODE_OFF
                zenModeController.setZen(next, null, TAG)
            }.onFailure { Log.w(TAG, "Unable to toggle Do Not Disturb", it) }
            SCREENSHOT -> key(KeyEvent.KEYCODE_SYSRQ)
            POWER -> try {
                WindowManagerGlobal.getWindowManagerService()?.showGlobalActions()
            } catch (e: Exception) {
                // Not now.
            }
            ASSISTANT -> key(KeyEvent.KEYCODE_ASSIST)
            CAMERA -> activityStarter.postStartActivityDismissingKeyguard(
                Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0
            )
        }
    }

    private fun currentUserContext(): Context? = runCatching {
        context.createContextAsUser(UserHandle.of(ActivityManager.getCurrentUser()), 0)
    }.getOrElse { error ->
        Log.w(TAG, "Unable to create current-user Pie context", error)
        null
    }

    private fun key(code: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_FROM_SYSTEM or KeyEvent.FLAG_VIRTUAL_HARD_KEY, InputDevice.SOURCE_KEYBOARD)
            InputManagerGlobal.getInstance().injectInputEvent(
                event, android.hardware.input.InputManager.INJECT_INPUT_EVENT_MODE_ASYNC
            )
        }
    }

    /** The pie itself, drawn around the point where the thumb is held. */
    private class PieView(
        context: Context,
        private val slices: List<String>,
        appIcons: Map<String, Drawable>,
        recentBottomUp: Boolean?,
        private val cx: Float,
        private val cy: Float,
        private val style: Int,
        private val surfaceStyle: Int,
        private val firstColor: Int,
        private val secondColor: Int,
        private val glowIntensity: Int,
        private val neonTransparency: Int,
        private val showClock: Boolean,
        private val clockPill: Boolean,
        spacing: Int,
        scale: Float,
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val inner = slices.take(3)
        private val outer = slices.drop(3)
        private val appSlices = appIcons.keys.toList().let { slices ->
            // Arc order starts at the top on the left edge, and bottom on the right.
            if (recentBottomUp != null && recentBottomUp !=
                (cx > resources.displayMetrics.widthPixels / 2f)) slices.reversed() else slices
        }
        private val r0 = 36 * density * scale
        private val r1 = 84 * density * scale
        private val extraGap = spacing.coerceIn(0, 12) * density * scale
        private val r2 = 88 * density * scale + extraGap
        private val r3 = 140 * density * scale + extraGap
        private val r4 = 144 * density * scale + 2 * extraGap
        private val r5 = 196 * density * scale + 2 * extraGap
        private val onRight = cx > resources.displayMetrics.widthPixels / 2f
        // The half facing into the screen.
        private val start = if (onRight) 90f else -90f
        private val accent = context.getColor(android.R.color.system_accent1_400)
        private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            maskFilter = BlurMaskFilter(10 * density, BlurMaskFilter.Blur.NORMAL)
        }
        private val glowBitmaps = HashMap<String, Bitmap>()
        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val path = Path()
        private val icons = HashMap<String, Drawable>()
        private var selected: String? = null

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            for (slice in slices) {
                val icon = runCatching { context.getDrawable(ICONS.getValue(slice))?.mutate() }
                    .getOrNull()
                icon?.let { icons[slice] = it }
            }
            appIcons.forEach { (key, icon) -> icons[key] = icon.mutate() }
        }

        fun selectedSlice() = selected

        fun select(x: Float, y: Float): Boolean {
            val d = hypot(x - cx, y - cy)
            val angle = norm(Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble())).toFloat())
            val ring = when {
                d in r0..r1 -> inner
                d in r2..(if (appSlices.isEmpty()) r3 * 1.4f else r3) -> outer.ifEmpty { inner }
                appSlices.isNotEmpty() && d in r4..r5 * 1.4f -> appSlices
                else -> null
            }
            val pick = ring?.let { list ->
                val sweep = 180f / list.size
                val rel = norm(angle - start)
                if (rel > 180f) null else list.getOrNull((rel / sweep).toInt().coerceAtMost(list.size - 1))
            }
            if (pick == selected) return false
            selected = pick
            invalidate()
            return pick != null
        }

        private fun norm(a: Float): Float = ((a % 360f) + 360f) % 360f

        override fun onDraw(canvas: Canvas) {
            val glass = style == STYLE_GLASS
            val classic = style == STYLE_CLASSIC
            drawRing(canvas, inner, r0, r1, glass, classic)
            if (outer.isNotEmpty()) drawRing(canvas, outer, r2, r3, glass, classic)
            if (appSlices.isNotEmpty()) drawRing(canvas, appSlices, r4, r5, glass, classic)
            if (showClock) {
                val radius = if (appSlices.isEmpty()) r3 else r5
                var labelX = cx + (if (onRight) -1 else 1) * (radius * 0.6f)
                var labelY = (cy - radius - 28 * density).coerceAtLeast(30 * density)
                val time = DateFormat.getTimeFormat(context).format(System.currentTimeMillis())
                textPaint.textSize = 30 * density
                textPaint.alpha = 255
                if (clockPill) {
                    val pad = 12 * density
                    val pillWidth = textPaint.measureText(time) + 2 * pad
                    val halfWidth = pillWidth / 2
                    labelX = labelX.coerceIn(halfWidth + pad,
                        (width - halfWidth - pad).coerceAtLeast(halfWidth + pad))
                    labelY = labelY.coerceIn(42 * density,
                        (height - 34 * density).coerceAtLeast(42 * density))
                    val bounds = RectF(labelX - halfWidth, labelY - 32 * density,
                        labelX + halfWidth, labelY + 29 * density)
                    drawClockPill(canvas, bounds)
                }
                val lightPill = clockPill && (style == STYLE_COLOR || style == STYLE_DUAL_COLOR) &&
                    (Color.luminance(firstColor) + Color.luminance(
                        if (style == STYLE_DUAL_COLOR) secondColor else firstColor)) / 2f > .5f
                textPaint.color = if (lightPill) Color.BLACK else Color.WHITE
                canvas.drawText(time, labelX, labelY, textPaint)
                val level = context.getSystemService(BatteryManager::class.java)
                    ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 0
                textPaint.textSize = 13 * density
                textPaint.alpha = 190
                canvas.drawText("$level%", labelX, labelY + 20 * density, textPaint)
            }
        }

        private fun drawClockPill(canvas: Canvas, bounds: RectF) {
            val pill = Path().apply { addRoundRect(bounds, bounds.height() / 2,
                bounds.height() / 2, Path.Direction.CW) }
            val neon = style == STYLE_NEON || style == STYLE_DUAL_NEON
            val colored = style == STYLE_COLOR || style == STYLE_DUAL_COLOR
            val end = if (style == STYLE_DUAL_NEON || style == STYLE_DUAL_COLOR)
                secondColor else firstColor
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            if (neon) drawNeonHalo(canvas, "clock_pill", pill)
            if (neon || colored) {
                val opacity = (100 - neonTransparency) * 255 / 100
                val startFill = if (neon) (firstColor and 0x00ffffff) or
                    (minOf(Color.alpha(firstColor), opacity) shl 24) else firstColor
                val endFill = if (neon) (end and 0x00ffffff) or
                    (minOf(Color.alpha(end), opacity) shl 24) else end
                paint.shader = LinearGradient(bounds.left, 0f, bounds.right, 0f,
                    startFill, endFill, Shader.TileMode.CLAMP)
            } else {
                paint.color = if (style == STYLE_GLASS) 0x59FFFFFF else 0xE6202020.toInt()
            }
            canvas.drawPath(pill, paint)
            drawSurfaceStyle(canvas, pill)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            paint.color = if (style == STYLE_GLASS) 0x80FFFFFF.toInt() else 0x26FFFFFF
            if (neon && glowIntensity > 0) {
                paint.shader = LinearGradient(bounds.left, 0f, bounds.right, 0f,
                    firstColor, end, Shader.TileMode.CLAMP)
                paint.alpha = glowIntensity * 230 / 100
            }
            canvas.drawPath(pill, paint)
        }

        // Cache each slice's soft halo on a software canvas. The normal
        // hardware canvas ignores mask filters; keep the blur outside the slice.
        private fun drawNeonHalo(canvas: Canvas, slice: String, shape: Path) {
            val bounds = RectF()
            shape.computeBounds(bounds, true)
            if (bounds.isEmpty) return
            if (glowIntensity <= 0) return
            val blur = (2f + 14f * glowIntensity / 100f) * density
            val pad = kotlin.math.ceil(blur * 3f).toInt()
            val end = if (style == STYLE_DUAL_NEON) secondColor else firstColor
            val bitmap = glowBitmaps.getOrPut(slice) {
                val w = kotlin.math.ceil((bounds.width() + pad * 2f) * .5f).toInt().coerceAtLeast(1)
                val h = kotlin.math.ceil((bounds.height() + pad * 2f) * .5f).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { image ->
                    Canvas(image).apply {
                        scale(.5f, .5f)
                        translate(pad - bounds.left, pad - bounds.top)
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = LinearGradient(bounds.left, 0f, bounds.right, 0f,
                                firstColor, end, Shader.TileMode.CLAMP)
                            alpha = glowIntensity * 65 * 255 / 10000
                            maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
                        }
                        drawPath(shape, paint)
                    }
                }
            }
            canvas.save()
            canvas.clipOutPath(shape)
            canvas.drawBitmap(bitmap, null, RectF(bounds.left - pad, bounds.top - pad,
                bounds.right + pad, bounds.bottom + pad), bitmapPaint)
            canvas.restore()
        }

        private fun drawSurfaceStyle(canvas: Canvas, shape: Path) {
            if (surfaceStyle == 0) return
            val bounds = RectF().also { shape.computeBounds(it, true) }
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.save()
            canvas.clipPath(shape)
            if (surfaceStyle == 2 || surfaceStyle == 3 || surfaceStyle == 5 || surfaceStyle == 7) {
                val first = if (surfaceStyle == 3) 0x40000000 else 0x40ffffff
                val last = if (surfaceStyle == 2) Color.TRANSPARENT else 0x33000000
                p.shader = LinearGradient(bounds.left, bounds.top,
                    if (surfaceStyle == 7) bounds.right else bounds.left,
                    if (surfaceStyle == 7) bounds.top else bounds.bottom,
                    first, last, Shader.TileMode.CLAMP)
                canvas.drawRect(bounds, p)
                p.shader = null
            }
            if (surfaceStyle == 6) {
                p.color = 0x29ffffff
                canvas.drawRect(bounds.left, bounds.top, bounds.centerX(), bounds.bottom, p)
                p.color = 0x29000000
                canvas.drawRect(bounds.centerX(), bounds.top, bounds.right, bounds.bottom, p)
            }
            if (surfaceStyle in intArrayOf(1, 2, 4, 5, 6)) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = density * if (surfaceStyle == 1 || surfaceStyle == 6) 2f else 1f
                p.color = 0x80ffffff.toInt()
                canvas.drawPath(shape, p)
            }
            canvas.restore()
        }

        private fun drawRing(canvas: Canvas, list: List<String>, ra: Float, rb: Float,
                glass: Boolean, classic: Boolean) {
            val sweep = 180f / list.size
            val gap = 1.5f
            list.forEachIndexed { i, slice ->
                val a0 = start + i * sweep + gap / 2
                path.reset()
                path.arcTo(RectF(cx - rb, cy - rb, cx + rb, cy + rb), a0, sweep - gap)
                path.arcTo(RectF(cx - ra, cy - ra, cx + ra, cy + ra), a0 + sweep - gap, -(sweep - gap))
                path.close()
                val on = slice == selected
                val neon = style == STYLE_NEON || style == STYLE_DUAL_NEON
                val color = style == STYLE_COLOR || style == STYLE_DUAL_COLOR
                val endColor = if (style == STYLE_DUAL_COLOR || style == STYLE_DUAL_NEON)
                    secondColor else firstColor
                segPaint.shader = null
                segPaint.color = when {
                    neon -> (firstColor and 0x00ffffff) or (if (on) 0x50000000 else 0x28000000)
                    color -> firstColor
                    on -> accent
                    glass -> 0x59FFFFFF
                    classic -> 0xE6202020.toInt()
                    else -> 0xE6120A0C.toInt()
                }
                if (neon || color) {
                    val bounds = RectF().also { path.computeBounds(it, true) }
                    val fillFirst = if (neon) (firstColor and 0x00ffffff) or
                        (minOf(Color.alpha(firstColor), (100 - neonTransparency) * 255 / 100) shl 24) else firstColor
                    val fillEnd = if (neon) (endColor and 0x00ffffff) or
                        (minOf(Color.alpha(endColor), (100 - neonTransparency) * 255 / 100) shl 24) else endColor
                    segPaint.shader = LinearGradient(bounds.left, 0f, bounds.right.coerceAtLeast(bounds.left + 1f), 0f,
                        fillFirst, fillEnd, Shader.TileMode.CLAMP)
                    segPaint.alpha = 255
                }
                if (neon) drawNeonHalo(canvas, slice, path)
                if (on && glass) canvas.drawPath(path, glowPaint)
                canvas.drawPath(path, segPaint)
                segPaint.shader = null
                drawSurfaceStyle(canvas, path)
                if (neon && glowIntensity > 0) {
                    val bounds = RectF().also { path.computeBounds(it, true) }
                    canvas.save()
                    canvas.clipPath(path)
                    strokePaint.shader = LinearGradient(bounds.left, 0f,
                        bounds.right.coerceAtLeast(bounds.left + 1f), 0f,
                        firstColor, endColor, Shader.TileMode.CLAMP)
                    for (layer in 5 downTo 1) {
                        strokePaint.strokeWidth = layer * 2f * density
                        val selectionStrength = if (on) 100 else 70
                        strokePaint.alpha = (if (layer == 1) glowIntensity * 230 / 100
                            else glowIntensity * 25 / 100) * selectionStrength / 100
                        canvas.drawPath(path, strokePaint)
                    }
                    strokePaint.shader = null
                    canvas.restore()
                    strokePaint.strokeWidth = density
                    strokePaint.alpha = 255
                } else {
                    strokePaint.color = if (glass) 0x80FFFFFF.toInt() else 0x26FFFFFF
                    canvas.drawPath(path, strokePaint)
                }
                val mid = Math.toRadians((a0 + (sweep - gap) / 2).toDouble())
                val rm = (ra + rb) / 2
                val ix = cx + rm * cos(mid).toFloat()
                val iy = cy + rm * sin(mid).toFloat()
                val maxHalf = rm * sin(Math.toRadians((sweep / 2).toDouble())).toFloat() * 0.8f
                val half = minOf(12 * density * (if (on) 1.2f else 1f), maxHalf)
                icons[slice]?.let {
                    if (!slice.startsWith(APP_PREFIX) && !slice.startsWith(RECENT_PREFIX)) {
                        val lightColor = color && (Color.luminance(firstColor)
                            + Color.luminance(endColor)) / 2f > .5f
                        it.setTint(if (glass && !on || lightColor) 0xFF1B1517.toInt() else Color.WHITE)
                    }
                    it.setBounds((ix - half).toInt(), (iy - half).toInt(), (ix + half).toInt(), (iy + half).toInt())
                    it.draw(canvas)
                }
            }
        }
    }

    companion object {
        private const val TAG = "RRPie"
        const val KEY_ENABLED = "pie_controls"
        /** 0 left, 1 right, 2 both. */
        const val KEY_EDGES = "pie_edges"
        /** 0 lower third, 1 middle third, 2 whole edge. */
        const val KEY_ZONE = "pie_zone"
        /** Comma-separated slices, inner ring first. */
        const val KEY_ITEMS = "pie_items"
        const val KEY_APPS = "pie_apps"
        const val KEY_APPS_ENABLED = "pie_apps_enabled"
        const val KEY_APP_ICON_PACK = "pie_app_icon_pack"
        const val KEY_APPS_MODE = "pie_apps_mode"
        const val KEY_APPS_LIMIT = "pie_apps_limit"
        const val KEY_RECENT_ORDER = "pie_recent_order"
        private const val APP_PREFIX = "app:"
        private const val RECENT_PREFIX = "recent:"
        private const val MAX_APPS = 12
        /** 0 neon, 1 glass, 2 classic, 3 dual neon, 4 color, 5 dual color. */
        const val KEY_STYLE = "pie_style"
        const val KEY_SURFACE_STYLE = "pie_surface_style"
        const val KEY_FIRST_COLOR = "pie_first_color"
        const val KEY_SECOND_COLOR = "pie_second_color"
        const val KEY_GLOW_INTENSITY = "pie_glow_intensity"
        const val KEY_NEON_TRANSPARENCY = "pie_neon_transparency"
        const val KEY_CLOCK = "pie_clock"
        const val KEY_CLOCK_PILL = "pie_clock_pill"
        const val KEY_RING_SPACING = "pie_ring_spacing"
        /** 60 to 150, percent. */
        const val KEY_SIZE = "pie_size"
        const val KEY_HOLD = "pie_hold_duration"
        const val KEY_EDGE_WIDTH = "pie_edge_width"
        const val KEY_TOLERANCE = "pie_movement_tolerance"
        private val KEYS = arrayOf(KEY_ENABLED, KEY_EDGES, KEY_ZONE, KEY_ITEMS, KEY_STYLE, KEY_CLOCK,
            KEY_SIZE, KEY_HOLD, KEY_EDGE_WIDTH, KEY_TOLERANCE, KEY_APPS, KEY_APP_ICON_PACK, KEY_APPS_ENABLED,
            KEY_CLOCK_PILL, KEY_RING_SPACING,
            KEY_APPS_MODE, KEY_APPS_LIMIT, KEY_RECENT_ORDER,
            KEY_SURFACE_STYLE, KEY_FIRST_COLOR, KEY_SECOND_COLOR, KEY_GLOW_INTENSITY, KEY_NEON_TRANSPARENCY)

        private const val EDGES_LEFT = 0
        private const val EDGES_RIGHT = 1
        private const val EDGES_BOTH = 2
        private const val ZONE_LOWER = 0
        private const val ZONE_MIDDLE = 1
        private const val ZONE_WHOLE = 2
        private const val STYLE_NEON = 0
        private const val STYLE_GLASS = 1
        private const val STYLE_CLASSIC = 2
        private const val STYLE_DUAL_NEON = 3
        private const val STYLE_COLOR = 4
        private const val STYLE_DUAL_COLOR = 5

        private const val BACK = "back"
        private const val HOME = "home"
        private const val RECENTS = "recents"
        private const val NOTIFICATIONS = "notifications"
        private const val FLASHLIGHT = "flashlight"
        private const val WIFI = "wifi"
        private const val BLUETOOTH = "bluetooth"
        private const val ROTATION = "rotation"
        private const val DND = "dnd"
        private const val SCREENSHOT = "screenshot"
        private const val POWER = "power"
        private const val ASSISTANT = "assistant"
        private const val CAMERA = "camera"
        private const val DEFAULT_ITEMS = "back,home,recents,notifications,flashlight,screenshot,power"
        private val ICONS = mapOf(
            BACK to R.drawable.rr_pie_back, HOME to R.drawable.rr_pie_home,
            RECENTS to R.drawable.rr_pie_recents, NOTIFICATIONS to R.drawable.rr_pie_notifications,
            FLASHLIGHT to R.drawable.rr_ql_flashlight, SCREENSHOT to R.drawable.rr_pie_screenshot,
            POWER to R.drawable.rr_pie_power, ASSISTANT to R.drawable.rr_pie_assistant,
            WIFI to R.drawable.vd_wifi, BLUETOOTH to R.drawable.qs_bluetooth_icon_on,
            ROTATION to R.drawable.qs_auto_rotate_icon_on, DND to R.drawable.qs_dnd_icon_on,
            CAMERA to R.drawable.rr_ql_camera,
        )
        private val ACTIONS = ICONS.keys
    }
}
