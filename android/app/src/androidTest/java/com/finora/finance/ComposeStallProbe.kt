package com.finora.finance

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.runtime.Recomposer
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * DIAGNOSTICS ONLY (no behaviour, assertion, timeout or synchronisation is changed by this class).
 *
 * Purpose: when a Compose UI test stalls (the UI stops reacting to state changes although the view-model state has
 * changed) tell apart: (a) the Recomposer not processing invalidations, (b) frames/draw passes not being delivered,
 * (c) the activity window not focused/visible, (d) main-thread starvation, (e) the compose test clock not advancing.
 *
 * Everything is passive and bounded:
 *  - Activity lifecycle transitions are logged through [Application.ActivityLifecycleCallbacks] (supported API).
 *  - A sampler thread wakes once per second, posts ONE small runnable to the main looper and waits at most
 *    [PING_TIMEOUT_MS] for it (this is the main-thread ping; on timeout the line says MAIN_BLOCKED).
 *  - The runnable records window focus/visibility and (re-)registers a passive [ViewTreeObserver.OnPreDrawListener]
 *    (it returns true, never cancels a draw) whose counter shows whether view-tree draw passes are still happening.
 *    It does NOT request frames (no Choreographer callback is posted, so it cannot mask missing frames).
 *  - Recomposer state comes from [Recomposer.runningRecomposers] (experimental but public compose-runtime API):
 *    changeCount (monotonic count of applied changes) and hasPendingWork. If that API were ever unavailable at
 *    runtime the field is reported as "recomposerInfo=UNAVAILABLE(<exception>)" instead of being invented.
 *  - At most [MAX_LINES] sampler lines are written per test, with tag FinoraStall.
 * No user data is logged: only identity hashes, counters and enum names.
 */
class ComposeStallProbe(
    private val autoAdvanceProvider: () -> Boolean
) {
    private val running = AtomicBoolean(false)
    private val drawPasses = AtomicLong(0)
    private val current = AtomicReference<WeakReference<Activity>?>(null)
    private val lastMainInfo = AtomicReference("main=NA")
    private var registeredOn: WeakReference<Activity>? = null
    private var startedAt = 0L
    private var thread: Thread? = null
    private var app: Application? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        private fun log(a: Activity, e: String) {
            current.set(WeakReference(a))
            Log.i(TAG, "lifecycle ${elapsed()} activity=#${System.identityHashCode(a)} event=$e")
        }
        override fun onActivityCreated(a: Activity, s: Bundle?) = log(a, "CREATED")
        override fun onActivityStarted(a: Activity) = log(a, "STARTED")
        override fun onActivityResumed(a: Activity) = log(a, "RESUMED")
        override fun onActivityPaused(a: Activity) = log(a, "PAUSED")
        override fun onActivityStopped(a: Activity) = log(a, "STOPPED")
        override fun onActivitySaveInstanceState(a: Activity, s: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = log(a, "DESTROYED")
    }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        drawPasses.incrementAndGet()
        true
    }

    private fun elapsed(): String = "+${SystemClock.elapsedRealtime() - startedAt}ms"

    fun start(application: Application) {
        if (!running.compareAndSet(false, true)) return
        app = application
        startedAt = SystemClock.elapsedRealtime()
        application.registerActivityLifecycleCallbacks(lifecycleCallbacks)
        thread = Thread({
            var lines = 0
            while (running.get() && lines < MAX_LINES) {
                try {
                    Thread.sleep(SAMPLE_INTERVAL_MS)
                } catch (e: InterruptedException) {
                    break
                }
                if (!running.get()) break
                Log.i(TAG, "sample ${elapsed()} ${describe()}")
                lines++
            }
        }, "finora-stall-probe").also { it.isDaemon = true; it.start() }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        thread?.interrupt()
        thread = null
        app?.unregisterActivityLifecycleCallbacks(lifecycleCallbacks)
        app = null
    }

    /** One-line snapshot (safe to call from any NON-main thread; blocks at most [PING_TIMEOUT_MS]). */
    fun describe(): String {
        val pingStart = SystemClock.elapsedRealtime()
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                val a = current.get()?.get()
                if (a == null) {
                    lastMainInfo.set("main=NO_ACTIVITY")
                } else {
                    val decor = a.window?.decorView
                    if (decor != null && registeredOn?.get() !== a) {
                        decor.viewTreeObserver.addOnPreDrawListener(preDraw)
                        registeredOn = WeakReference(a)
                    }
                    lastMainInfo.set(
                        "activity=#${System.identityHashCode(a)} finishing=${a.isFinishing} windowFocus=${a.hasWindowFocus()} " +
                            "decorVisibility=${decor?.visibility} decorShown=${decor?.isShown} decorAttached=${decor?.isAttachedToWindow}"
                    )
                }
            } finally {
                latch.countDown()
            }
        }
        val answered = latch.await(PING_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        val ping = if (answered) "${SystemClock.elapsedRealtime() - pingStart}ms" else ">${PING_TIMEOUT_MS}ms MAIN_BLOCKED"
        return "mainPing=$ping ${lastMainInfo.get()} drawPasses=${drawPasses.get()} testClockAutoAdvance=${runCatching { autoAdvanceProvider() }.getOrNull()} ${recomposerSummary()}"
    }

    @OptIn(ExperimentalComposeApi::class)
    private fun recomposerSummary(): String = try {
        val infos = Recomposer.runningRecomposers.value
        "recomposers=${infos.size}[" + infos.joinToString(";") { info ->
            val state = runBlocking { withTimeoutOrNull(300L) { info.state.first() } }
            "state=$state changeCount=${info.changeCount} hasPendingWork=${info.hasPendingWork}"
        } + "]"
    } catch (t: Throwable) {
        "recomposerInfo=UNAVAILABLE(${t.javaClass.simpleName})"
    }

    companion object {
        const val TAG = "FinoraStall"
        private const val SAMPLE_INTERVAL_MS = 1_000L
        private const val PING_TIMEOUT_MS = 2_000L
        private const val MAX_LINES = 120
    }
}
