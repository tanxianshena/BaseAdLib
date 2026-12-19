package com.tzh.ad.csj

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import com.bytedance.sdk.openadsdk.AdSlot
import com.bytedance.sdk.openadsdk.TTAdConstant
import com.bytedance.sdk.openadsdk.TTAdNative
import com.bytedance.sdk.openadsdk.TTAdSdk
import com.bytedance.sdk.openadsdk.TTRewardVideoAd
import java.lang.ref.WeakReference

/** Main-thread only. Multiple slots can load independently, but only one video may be presented. */
internal object RewardAds {
    private val cache = RewardCache<TTRewardVideoAd>(::destroy)
    private val loads = mutableMapOf<String, Load>()
    private var active: Presentation? = null
    private var generation = 0L

    private fun destroy(ad: TTRewardVideoAd?) {
        runCatching { ad?.mediationManager?.destroy() }
    }

    fun peek(): TTRewardVideoAd? {
        val id = cache.selected ?: return null
        return if (CsjAds.allowed(AdFormat.REWARDED, id)) cache.peek() else null
    }

    fun clearCache() {
        generation++
        cache.clear()
        val pending = active?.takeUnless { it.opening }
        loads.values.toList().forEach { it.discard() }
        pending?.result?.videoClosed()
    }

    fun preload(context: Context, id: String, onError: (String) -> Unit = {}) {
        if (!CsjAds.allowed(AdFormat.REWARDED, id)) return onError("激励视频暂不可用")
        if (cache.select(id) == null) load(context, id, null, onError)
    }

    fun show(activity: Activity, id: String, listener: RewardListener) {
        if (!usable(activity) || !CsjAds.allowed(AdFormat.REWARDED, id)) return listener.onClosed()
        if (active != null) return listener.onError("广告正在准备或展示，请稍候")
        val request = Presentation(activity, id, listener)
        active = request
        activity.application.registerActivityLifecycleCallbacks(request)
        val cached = cache.take(id)
        if (cached != null) request.present(cached) else load(activity, id, request, null)
    }

    private fun load(context: Context, id: String, request: Presentation?, error: ((String) -> Unit)?) {
        val pending = loads[id] ?: Load(id)
        if (request != null) pending.request = request
        if (error != null) pending.errors += error
        if (loads[id] === pending) return
        loads[id] = pending
        main.postDelayed(pending.timeout, 10_000L)
        try {
            val slot = AdSlot.Builder().setCodeId(id)
                .setOrientation(TTAdConstant.ORIENTATION_VERTICAL).build()
            val loader = TTAdSdk.getAdManager().createAdNative(context.applicationContext)
            if (!CsjAds.allowed(AdFormat.REWARDED, id)) return pending.cancel()
            loader.loadRewardVideoAd(slot, pending)
        } catch (e: Exception) {
            pending.fail("广告加载失败，请稍后重试")
        } catch (e: LinkageError) {
            pending.fail("广告 SDK 加载失败")
        }
    }

    private class Load(val id: String) : TTAdNative.RewardVideoAdListener {
        var request: Presentation? = null
        val errors = mutableListOf<(String) -> Unit>()
        val timeout = Runnable { fail("广告加载超时，请重试") }
        private var loaded: TTRewardVideoAd? = null
        private var cached = false

        // The SDK may deliver both cached overloads, or callbacks from a previous timed-out load.
        fun discard() {
            if (loads[id] !== this) return
            loads.remove(id)
            main.removeCallbacks(timeout)
            destroy(loaded)
            loaded = null
            request = null
            errors.clear()
        }

        fun cancel() = fail("激励视频暂不可用", cancelled = true)

        fun fail(message: String, cancelled: Boolean = false) {
            if (loads[id] !== this) return
            val target = request
            val callbacks = errors.toList()
            discard()
            if (cancelled) target?.result?.videoClosed() else target?.result?.failed(message)
            callbacks.forEach { runCatching { it(message) } }
        }

        private fun ready(ad: TTRewardVideoAd?) {
            if (loads[id] !== this) return
            cached = true
            if (ad == null) return // Wait for the other callback, bounded by the load timeout.
            loaded = ad
            if (!CsjAds.allowed(AdFormat.REWARDED, id)) return cancel()
            val target = request
            loaded = null
            discard()
            if (target != null && active === target) target.present(ad) else cache.put(id, ad)
        }

        override fun onError(code: Int, message: String?) = onMain {
            fail(message?.takeIf { it.isNotBlank() } ?: "广告加载失败")
        }

        override fun onRewardVideoAdLoad(ad: TTRewardVideoAd?) = onMain {
            if (loads[id] !== this) return@onMain
            loaded = ad
            if (cached) ready(ad)
        }

        override fun onRewardVideoCached() = onMain { ready(loaded) }
        override fun onRewardVideoCached(ad: TTRewardVideoAd?) = onMain { ready(ad ?: loaded) }
    }

    private class Presentation(activity: Activity, val id: String, listener: RewardListener) :
        TTRewardVideoAd.RewardAdInteractionListener, Application.ActivityLifecycleCallbacks {
        private val host = WeakReference(activity)
        private val application = activity.application
        private val epoch = generation
        private var video: TTRewardVideoAd? = null
        val result = RewardVerification(listener) { release() }
        var opening = false
            private set
        private var leftHost = false
        private var refilling = false
        private val timeout = Runnable {
            if (result.shown) result.videoClosed() else result.failed("广告未能打开，请重新加载")
        }
        private val returned = Runnable {
            if (host.get()?.let(::usable) == true) result.videoClosed()
        }

        fun present(ad: TTRewardVideoAd) {
            video = ad
            val owner = host.get()
            if (owner == null || !usable(owner) || !CsjAds.allowed(AdFormat.REWARDED, id)) {
                return result.videoClosed()
            }
            try {
                ad.setRewardAdInteractionListener(this)
                result.ready()
                // onLoaded may synchronously finish the host, change privacy settings or clear the cache.
                if (active !== this || !usable(owner) || !CsjAds.allowed(AdFormat.REWARDED, id)) {
                    return result.videoClosed()
                }
                opening = true
                main.postDelayed(timeout, 12_000L)
                ad.showRewardVideoAd(owner)
            } catch (e: Exception) {
                result.failed("广告展示失败，请稍后重试")
            } catch (e: LinkageError) {
                result.failed("广告 SDK 展示失败")
            }
        }

        override fun onActivityPaused(activity: Activity) {
            if (activity !== host.get()) return
            main.removeCallbacks(returned)
            if (opening) leftHost = true else result.videoClosed()
        }
        override fun onActivityResumed(activity: Activity) {
            if (activity === host.get() && leftHost) {
                leftHost = false
                main.postDelayed(returned, 1_200L)
            }
        }
        override fun onActivityDestroyed(activity: Activity) {
            if (activity === host.get()) result.videoClosed()
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit

        private fun release() {
            if (active !== this) return
            active = null
            main.removeCallbacks(timeout)
            main.removeCallbacks(returned)
            application.unregisterActivityLifecycleCallbacks(this)
            loads[id]?.takeIf { it.request === this }?.request = null
            destroy(video)
            video = null
            refill()
        }

        private fun refill() {
            if (refilling || !result.shown) return
            refilling = true
            main.postDelayed({
                val owner = host.get()
                if (generation == epoch && cache.selected == id && owner != null &&
                    !owner.isDestroyed && !owner.isFinishing &&
                    CsjAds.allowed(AdFormat.REWARDED, id)
                ) preload(owner.applicationContext, id)
            }, 800L)
        }

        override fun onAdShow() = onMain {
            if (active === this && !result.shown) {
                main.removeCallbacks(timeout)
                main.postDelayed(timeout, 180_000L)
                result.started()
            }
        }
        override fun onAdClose() = onMain { result.videoClosed() }
        override fun onVideoError() = onMain { result.failed("播放失败，请稍后重试") }
        override fun onVideoComplete() = onMain { if (active === this) refill() }
        override fun onAdVideoBarClick() = Unit
        override fun onSkippedVideo() = Unit
        override fun onRewardVerify(
            valid: Boolean, amount: Int, name: String?, errorCode: Int, errorMessage: String?
        ) = onMain { result.verified(valid) }
        override fun onRewardArrived(valid: Boolean, type: Int, extra: Bundle?) =
            onMain { result.verified(valid) }
    }
}

/** A legacy peek can only expose the last requested slot, even when loads finish out of order. */
internal class RewardCache<T : Any>(private val dispose: (T) -> Unit) {
    private val entries = mutableMapOf<String, Entry>()
    var selected: String? = null
        private set

    private inner class Entry(val id: String, val ad: T) : Runnable {
        val expiry = SystemClock.elapsedRealtime() + 20 * 60_000L
        override fun run() {
            if (entries[id] !== this) return
            main.removeCallbacks(this)
            entries.remove(id)
            dispose(ad)
        }
    }

    fun put(id: String, ad: T) {
        entries[id]?.run()
        entries[id] = Entry(id, ad).also { main.postDelayed(it, 20 * 60_000L) }
    }

    fun peek(): T? {
        val id = selected ?: return null
        val entry = entries[id] ?: return null
        if (SystemClock.elapsedRealtime() < entry.expiry) return entry.ad
        entry.run()
        return null
    }

    fun select(id: String): T? {
        selected = id
        return peek()
    }

    fun take(id: String) = select(id)?.also { entries.remove(id)?.let(main::removeCallbacks) }
    fun clear() {
        selected = null
        entries.values.toList().forEach { it.run() }
    }
}
