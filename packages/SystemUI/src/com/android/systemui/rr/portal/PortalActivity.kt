// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.CancellationSignal
import android.os.PowerManager
import android.os.Process
import android.provider.AlarmClock
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Timer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.android.compose.theme.PlatformTheme
import com.android.systemui.qs.panels.data.repository.QsStyleRepository
import com.android.systemui.qs.panels.shared.model.LocalQsGlass
import com.android.systemui.qs.panels.shared.model.LocalQsGlassTune
import com.android.systemui.qs.panels.shared.model.LocalQsStyle
import com.android.systemui.qs.panels.shared.model.LocalQsTweaks
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FlashlightController
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One transient, user-scoped window. No startable, alarm, scheduled refresh or persistent index. */
class PortalActivity @Inject constructor(
    private val looks: QsStyleRepository,
    private val flashlight: FlashlightController,
    private val battery: BatteryController,
    private val notifications: Provider<NotifPipeline>,
) : ComponentActivity() {
    private val sources by lazy { PortalSources(this) }
    internal val options by lazy { PortalPersonalization(this, sources) }
    internal val actionsMenu by lazy { PortalActions(this, sources) }
    private var ready by mutableStateOf(false)
    private var query by mutableStateOf("")
    private var rows by mutableStateOf(emptyList<PortalResult>())
    private var busy by mutableStateOf(false)
    private var closed by mutableStateOf(false)
    internal val history by lazy { PortalHistory(this) }
    private var recent by mutableStateOf(emptyList<String>())
    private var job: Job? = null
    private var signal: CancellationSignal? = null
    private var listening = false
    private val dismiss = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = closePortal()
    }

    private fun allowed() = !closed && !isFinishing &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
        getSystemService(PowerManager::class.java)?.isInteractive == true &&
        sources.enabled("enabled")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!allowed()) {
            finish()
            return
        }
        // Theme.Translucent inherits a legacy opaque bar unless this window draws behind it.
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or
            WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        // Light glyphs on our dimmed backdrop even when the underlying app uses dark icons.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        window.insetsController?.show(WindowInsets.Type.statusBars())
        registerReceiver(dismiss, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_SWITCHED)
            addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
        }, Context.RECEIVER_NOT_EXPORTED)
        listening = true
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                options.load()
                history.read()
            }
            if (!closed && allowed()) {
                ready = true
                if (sources.enabled("history", true) && !options.learning) recent = saved
                else if (saved.isNotEmpty()) history.write(emptyList())
            }
        }
        setContent {
            if (ready && !closed) {
                val style by looks.style.collectAsState()
                val tweaks by looks.tweaks.collectAsState()
                val glass by looks.glass.collectAsState()
                val tune by looks.glassTune.collectAsState()
                PlatformTheme {
                    CompositionLocalProvider(
                        LocalQsStyle provides style,
                        LocalQsTweaks provides tweaks,
                        LocalQsGlass provides glass,
                        LocalQsGlassTune provides tune,
                    ) {
                        PortalWindow(this, query, rows, busy, recent, ::removeRecent, ::type,
                            ::choose, ::closePortal) {
                            choose(PortalResult("", "") { open(portalDestination("portal")) })
                        }
                    }
                }
            }
        }
    }

    private fun cancelQuery() {
        job?.cancel()
        job = null
        signal?.cancel()
        signal = null
        rows = emptyList()
        busy = false
    }

    private fun type(value: String) = lookup(value, false)

    internal fun refreshPortal() = lookup(query, true)

    private fun lookup(value: String, refresh: Boolean) {
        if (closed || (!refresh && value == query) || value.length > 128) return
        cancelQuery()
        query = value
        val term = value.trim()
        if (term.isEmpty()) return
        busy = true
        val token = CancellationSignal()
        signal = token
        job = lifecycleScope.launch {
            try {
                // One trailing lookup per edit burst. Nothing repeats while the text is idle.
                delay(150)
                if (!allowed()) return@launch closePortal()
                val immediate = buildList {
                    if (sources.enabled("tools", true)) addAll(actions(term))
                    if (term.length >= 2 && sources.enabled("notifications")) {
                        addAll(publicNotifications(term))
                    }
                }
                rows = immediate
                val found = withContext(Dispatchers.IO) { sources.find(term, token) }
                ensureActive()
                if (signal === token && allowed()) {
                    val (targets, other) = found.partition { it.id.isNotEmpty() }
                    val ranked = PortalMatching.sorted(targets.distinctBy { it.id },
                        term, options.counts, options.aliases, options.initials)
                    rows = immediate + ranked + other
                }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                if (!token.isCanceled) android.util.Log.w("Portal", "Lookup unavailable")
            } finally {
                if (signal === token) busy = false
            }
        }
    }

    private fun actions(term: String): List<PortalResult> = buildList {
        val detail = getString(R.string.portal_tools)
        PortalMath.calculate(term)?.let { answer ->
            add(PortalResult(answer, getString(R.string.portal_calc), remember = true,
                symbol = Icons.Filled.Calculate) {
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                    ClipData.newPlainText("Portal", answer))
            })
        }
        PortalMath.seconds(term)?.let { seconds ->
            add(PortalResult(getString(R.string.portal_timer), term, remember = true,
                symbol = Icons.Filled.Timer) {
                open(Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false))
            })
        }
        if ("flashlight torch".matchesPortal(term) && flashlight.hasFlashlight() &&
            (flashlight.isAvailable || flashlight.isEnabled)) {
            val target = !flashlight.isEnabled
            val label = if (target) R.string.portal_torch_on else R.string.portal_torch_off
            add(PortalResult(getString(label), detail, remember = true,
                symbol = Icons.Filled.FlashlightOn) { flashlight.setFlashlight(target) })
        }
        if ("battery power saver".matchesPortal(term)) {
            val level = getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (level in 0..100) {
                add(PortalResult(getString(R.string.portal_level, level), detail, remember = true,
                    symbol = Icons.Filled.BatteryFull) {
                    open(Intent(Intent.ACTION_POWER_USAGE_SUMMARY).setPackage("com.android.settings"))
                })
            }
            val target = !battery.isPowerSave
            val label = if (target) R.string.portal_saver_on else R.string.portal_saver_off
            add(PortalResult(getString(label), detail, remember = true,
                symbol = Icons.Filled.BatterySaver) { battery.setPowerSaveMode(target) })
        }
    }

    private fun publicNotifications(term: String): List<PortalResult> =
        notifications.get().getAllNotifs().asSequence().mapNotNull { entry ->
            val sbn = entry.sbn
            val n = sbn.notification
            if (sbn.user != Process.myUserHandle() || entry.isSensitive().value ||
                n.visibility != Notification.VISIBILITY_PUBLIC) return@mapNotNull null
            val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                ?.take(120) ?: return@mapNotNull null
            val action = n.contentIntent ?: return@mapNotNull null
            if (!action.isActivity || !title.matchesPortal(term)) return@mapNotNull null
            PortalResult(title, getString(R.string.portal_notification),
                symbol = Icons.Filled.Notifications,
                loadIcon = { packageManager.getApplicationIcon(sbn.packageName) }) { action.send() }
        }.take(4).toList()

    internal fun open(intent: Intent) {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun removeRecent(term: String?) {
        if (!allowed()) return closePortal()
        recent = if (term == null) emptyList() else recent - term
        history.write(recent)
    }

    private fun choose(row: PortalResult) {
        if (!allowed()) return closePortal()
        val term = query.trim()
        try {
            row.run()
            options.record(row.id)
            if (!options.learning && row.remember && term.isNotEmpty() && sources.enabled("history", true)) {
                history.write(PortalHistory.promote(history.read(), term, history.limit))
            }
        } catch (e: PendingIntent.CanceledException) {
            unavailable()
        } catch (e: RuntimeException) {
            unavailable()
        }
        closePortal()
    }

    private fun unavailable() {
        Toast.makeText(this, R.string.portal_unavailable, Toast.LENGTH_SHORT).show()
    }

    private fun closePortal() {
        if (closed) return
        closed = true
        cancelQuery()
        query = ""
        recent = emptyList()
        if (listening) {
            unregisterReceiver(dismiss)
            listening = false
        }
        finish()
    }

    override fun onPause() {
        closePortal()
        super.onPause()
    }

    override fun onDestroy() {
        if (!closed) closePortal()
        super.onDestroy()
    }
}
