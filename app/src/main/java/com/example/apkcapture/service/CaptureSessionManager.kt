package com.example.apkcapture.service

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.example.apkcapture.model.CaptureEvent
import com.example.apkcapture.model.CaptureSessionMeta
import com.example.apkcapture.model.LiveCaptureState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object CaptureSessionManager {
    private const val MAX_LIVE_EVENTS = 500

    private val _liveState = MutableStateFlow(LiveCaptureState())
    val liveState: StateFlow<LiveCaptureState> = _liveState.asStateFlow()

    private val _sessionsVersion = MutableStateFlow(0)
    val sessionsVersion: StateFlow<Int> = _sessionsVersion.asStateFlow()

    private var isForegroundInternal: Boolean = true
    private var lastForegroundStartElapsed: Long = SystemClock.elapsedRealtime()
    private var accumulatedForegroundMs: Long = 0L

    @Volatile
    var onLifecycleChanged: ((isForeground: Boolean, activeMs: Long) -> Unit)? = null

    fun currentAppStateLabel(): String = if (isForegroundInternal) "FOREGROUND" else "BACKGROUND"

    fun currentActiveForegroundMs(): Long {
        return if (isForegroundInternal) {
            accumulatedForegroundMs + (SystemClock.elapsedRealtime() - lastForegroundStartElapsed).coerceAtLeast(0L)
        } else {
            accumulatedForegroundMs
        }
    }

    fun resetSessionTimer() {
        accumulatedForegroundMs = 0L
        lastForegroundStartElapsed = SystemClock.elapsedRealtime()
    }

    fun markAppForeground() {
        val nowElapsed = SystemClock.elapsedRealtime()
        val wasForeground = isForegroundInternal
        isForegroundInternal = true
        lastForegroundStartElapsed = nowElapsed
        _liveState.update { it.copy(isAppForeground = true, activeForegroundMs = currentActiveForegroundMs()) }
        if (!wasForeground) {
            onLifecycleChanged?.invoke(true, currentActiveForegroundMs())
        }
    }

    fun markAppBackground() {
        val nowElapsed = SystemClock.elapsedRealtime()
        val wasForeground = isForegroundInternal
        if (wasForeground) {
            accumulatedForegroundMs += (nowElapsed - lastForegroundStartElapsed).coerceAtLeast(0L)
        }
        isForegroundInternal = false
        val total = accumulatedForegroundMs
        _liveState.update { it.copy(isAppForeground = false, activeForegroundMs = total) }
        if (wasForeground) {
            onLifecycleChanged?.invoke(false, total)
        }
    }

    fun onSessionStarted(meta: CaptureSessionMeta, initialEvent: CaptureEvent) {
        resetSessionTimer()
        _liveState.value = LiveCaptureState(
            isRunning = true,
            sessionMeta = meta,
            events = listOf(initialEvent),
            isAppForeground = isForegroundInternal,
            activeForegroundMs = 0L,
            netSizeDelta = 0L,
            lastError = null
        )
        notifySessionsChanged()
    }

    fun onEventRecorded(updatedMeta: CaptureSessionMeta, event: CaptureEvent, netDelta: Long) {
        _liveState.update { current ->
            val merged = (current.events + event).takeLast(MAX_LIVE_EVENTS)
            current.copy(
                isRunning = true,
                sessionMeta = updatedMeta,
                events = merged,
                isAppForeground = isForegroundInternal,
                activeForegroundMs = currentActiveForegroundMs(),
                netSizeDelta = netDelta
            )
        }
    }

    fun onSessionStopped(finalMeta: CaptureSessionMeta?, stopEvent: CaptureEvent?) {
        _liveState.update { current ->
            val merged = if (stopEvent != null) {
                (current.events + stopEvent).takeLast(MAX_LIVE_EVENTS)
            } else {
                current.events
            }
            current.copy(
                isRunning = false,
                sessionMeta = finalMeta,
                events = merged,
                activeForegroundMs = currentActiveForegroundMs()
            )
        }
        notifySessionsChanged()
    }

    fun onError(message: String) {
        _liveState.update { it.copy(lastError = message) }
    }

    fun notifySessionsChanged() {
        _sessionsVersion.update { it + 1 }
    }

    fun startCapture(context: Context, apkPath: String, apkName: String) {
        val intent = Intent(context, ApkCaptureService::class.java).apply {
            action = ApkCaptureService.ACTION_START
            putExtra(ApkCaptureService.EXTRA_APK_PATH, apkPath)
            putExtra(ApkCaptureService.EXTRA_APK_NAME, apkName)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    fun stopCapture(context: Context) {
        val intent = Intent(context, ApkCaptureService::class.java).apply {
            action = ApkCaptureService.ACTION_STOP
        }
        context.startService(intent)
    }

    fun sendUserTag(context: Context, tagText: String) {
        val trimmed = tagText.trim()
        if (trimmed.isEmpty()) return
        val intent = Intent(context, ApkCaptureService::class.java).apply {
            action = ApkCaptureService.ACTION_ADD_TAG
            putExtra(ApkCaptureService.EXTRA_TAG_TEXT, trimmed)
        }
        context.startService(intent)
    }

    fun requestVerifyNow(context: Context) {
        val intent = Intent(context, ApkCaptureService::class.java).apply {
            action = ApkCaptureService.ACTION_VERIFY_NOW
        }
        context.startService(intent)
    }
}
