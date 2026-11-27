package com.example.services

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.example.utils.TelemetryBus

class EntityAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        ScreenReader.attachService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        ScreenReader.captureAndEmitFromService(this, forceEmit = false)
    }

    override fun onInterrupt() {
        TelemetryBus.logWarn("ACCESS", "EntityAccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        ScreenReader.detachService(this)
    }
}
