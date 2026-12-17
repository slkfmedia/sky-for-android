package com.sky.android

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock

/**
 * Lets Sky work when the phone is locked: wakes the screen and brings up the normal
 * unlock prompt (face, fingerprint or PIN). Android never lets an app skip that prompt,
 * but with face or fingerprint unlock it only takes a glance or a touch, and then Sky
 * carries on with the task by itself.
 */
object Unlock {
    @Volatile var outcome: Boolean? = null

    fun needed(ctx: Context): Boolean =
        ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !ctx.getSystemService(PowerManager::class.java).isInteractive

    /** Blocks (call it off the main thread). True once the phone is awake and unlocked. */
    fun ask(ctx: Context, speak: ((String) -> Unit)? = null, timeoutMs: Long = 30_000): Boolean {
        val km = ctx.getSystemService(KeyguardManager::class.java)
        val pm = ctx.getSystemService(PowerManager::class.java)
        if (!km.isKeyguardLocked && pm.isInteractive) return true
        outcome = null
        try {
            @Suppress("DEPRECATION")
            pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "sky:unlock").acquire(5_000)
        } catch (_: Exception) { }
        try {
            ctx.startActivity(Intent(ctx, UnlockActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        } catch (_: Exception) { }
        if (km.isKeyguardLocked && km.isDeviceSecure) speak?.invoke("Unlock your phone for me.")
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (!km.isKeyguardLocked && pm.isInteractive) {
                Thread.sleep(500)                 // let the home screen or last app appear
                return true
            }
            if (outcome == false && km.isKeyguardLocked) return false   // user backed out
            Thread.sleep(200)
        }
        return !km.isKeyguardLocked && pm.isInteractive
    }
}

/** Invisible screen that turns the display on and asks Android to show the unlock prompt. */
class UnlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) {
            Unlock.outcome = true
            finish()
            return
        }
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { Unlock.outcome = true; finish() }
            override fun onDismissCancelled() { Unlock.outcome = false; finish() }
            override fun onDismissError() { Unlock.outcome = false; finish() }
        })
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
