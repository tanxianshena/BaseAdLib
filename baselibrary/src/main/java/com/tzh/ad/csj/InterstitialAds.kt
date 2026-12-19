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
import com.bytedance.sdk.openadsdk.TTFullScreenVideoAd
import java.lang.ref.WeakReference

/** 每个广告位最多缓存一条。预加载和展示共用加载任务，只有主动调用 show 才能播放。 */
internal object InterstitialAds {
    private const val CACHE_MS = 20 * 60_000L
    private const val LOAD_MS = 10_000L
    private const val OPEN_MS = 12_000L
    private const val CLOSE_MS = 180_000L
    private const val RETURN_MS = 1_200L
    private const val REFILL_MS = 800L
    private const val UNAVAILABLE = "插屏广告当前不可用"

    private val cache = mutableMapOf<String, Cached>()
    private val loading = mutableMapOf<String, Load>()
    private var current: Display? = null

    fun preload(context: Context, id: String, onError: (String) -> Unit = {}) {
        prepare(context.applicationContext, id, onError)
    }

    fun show(activity: Activity, id: String, listener: AdListener) {
        if (!usable(activity)) return listener.onClosed()
        if (current != null) return listener.onError("插屏广告正在准备或展示")
        val display = Display(activity, id, listener)
        current = display
        activity.application.registerActivityLifecycleCallbacks(display)
        prepare(activity.applicationContext, id, null)
    }

    private fun allowed(id: String) = CsjAds.allowed(AdFormat.INTERSTITIAL, id)
    private fun pending(id: String) = current?.takeIf { it.id == id && !it.opening }

    private fun prepare(context: Context, id: String, onError: ((String) -> Unit)?) {
        if (!allowed(id)) {
            cache[id]?.expire()
            pending(id)?.finish()
            onError?.invoke(UNAVAILABLE)
            return
        }
        cache[id]?.let { entry ->
            if (SystemClock.elapsedRealtime() - entry.createdAt < CACHE_MS) {
                present(id)
                return
            }
            entry.expire()
        }
        val existing = loading[id]
        val request = existing ?: Load(id)
        if (onError != null) request.errors.add(onError)
        if (existing != null) return
        loading[id] = request
        request.start(context)
    }

    private fun destroy(ad: TTFullScreenVideoAd?) {
        runCatching { ad?.mediationManager?.destroy() }
    }

    private class Cached(val id: String, val ad: TTFullScreenVideoAd) {
        val createdAt = SystemClock.elapsedRealtime()
        val expiry = Runnable { expire() }

        fun expire() {
            if (cache[id] !== this) return
            cache.remove(id)
            main.removeCallbacks(expiry)
            destroy(ad)
        }
    }

    private class Load(val id: String) : TTAdNative.FullScreenVideoAdListener {
        val errors = mutableListOf<(String) -> Unit>()
        private var loaded: TTFullScreenVideoAd? = null
        private var cached = false
        private val timeout = Runnable { fail("插屏广告加载超时") }

        fun start(context: Context) {
            main.postDelayed(timeout, LOAD_MS)
            try {
                val slot = AdSlot.Builder().setCodeId(id)
                    .setOrientation(TTAdConstant.ORIENTATION_VERTICAL).build()
                val loader = TTAdSdk.getAdManager().createAdNative(context)
                if (!allowed(id)) return fail(UNAVAILABLE, cancelled = true)
                loader.loadFullScreenVideoAd(slot, this)
            } catch (_: Exception) {
                fail("插屏广告加载失败")
            } catch (_: LinkageError) {
                fail("插屏广告 SDK 不可用")
            }
        }

        override fun onError(code: Int, message: String?) = onMain {
            fail(message?.takeIf { it.isNotBlank() } ?: "插屏广告加载失败 ($code)")
        }

        override fun onFullScreenVideoAdLoad(ad: TTFullScreenVideoAd?) = onMain {
            if (loading[id] !== this) return@onMain
            loaded = ad
            if (cached) ready(ad)
        }

        // 旧版 SDK 只在加载回调传广告实例，两个回调的到达顺序都要支持。
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onFullScreenVideoCached() = onMain { ready(loaded) }
        override fun onFullScreenVideoCached(ad: TTFullScreenVideoAd?) = onMain { ready(ad ?: loaded) }

        private fun ready(ad: TTFullScreenVideoAd?) {
            if (loading[id] !== this) return
            cached = true
            if (ad == null) return
            if (!allowed(id)) {
                loaded = ad
                fail(UNAVAILABLE, cancelled = true)
                return
            }
            loading.remove(id)
            main.removeCallbacks(timeout)
            errors.clear()
            loaded = null
            val entry = Cached(id, ad)
            cache[id] = entry
            main.postDelayed(entry.expiry, CACHE_MS)
            present(id)
        }

        private fun fail(message: String, cancelled: Boolean = false) {
            if (loading[id] !== this) return
            loading.remove(id)
            main.removeCallbacks(timeout)
            destroy(loaded)
            loaded = null
            pending(id)?.finish(if (cancelled) null else message)
            errors.forEach { callback -> runCatching { callback(message) } }
            errors.clear()
        }
    }

    private fun present(id: String) {
        val display = pending(id) ?: return
        val activity = display.owner.get()
        if (activity == null || !usable(activity)) return display.finish()
        val entry = cache.remove(id) ?: return display.finish(UNAVAILABLE)
        main.removeCallbacks(entry.expiry)
        display.open(entry.ad, activity)
    }

    /** 用同一个请求对象判断回调归属，防止旧广告关闭时释放新广告的展示锁。 */
    private class Display(activity: Activity, val id: String, private var listener: AdListener?) :
        Application.ActivityLifecycleCallbacks, TTFullScreenVideoAd.FullScreenVideoAdInteractionListener {
        val owner = WeakReference(activity)
        private val application = activity.application
        private var ad: TTFullScreenVideoAd? = null
        val opening get() = ad != null
        private var shown = false
        private var refillScheduled = false
        private var leftOwner = false
        private val timeout = Runnable { finish(if (shown) null else "插屏广告打开超时") }
        private val returned = Runnable { if (owner.get()?.let(::usable) == true) finish() }

        fun open(video: TTFullScreenVideoAd, activity: Activity) {
            ad = video
            main.postDelayed(timeout, OPEN_MS)
            try {
                video.setFullScreenVideoAdInteractionListener(this)
                listener?.onLoaded()
                // 调用方可以在 onLoaded 中关闭页面或调整投放策略。
                if (current !== this || !usable(activity) || !allowed(id)) return finish()
                video.showFullScreenVideoAd(activity)
            } catch (_: Exception) {
                finish("插屏广告展示失败")
            } catch (_: LinkageError) {
                finish("插屏广告 SDK 不可用")
            }
        }

        override fun onAdShow() = onMain {
            if (current !== this || shown) return@onMain
            shown = true
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, CLOSE_MS)
            listener?.onShown()
        }

        override fun onAdClose() = onMain { finish() }
        override fun onVideoComplete() = onMain { if (current === this && shown) refill() }
        override fun onAdVideoBarClick() = Unit
        override fun onSkippedVideo() = Unit

        // 同时支持原生 Activity 和 ComponentActivity，仅跟踪发起请求的页面。
        override fun onActivityPaused(activity: Activity) {
            if (activity !== owner.get() || current !== this) return
            main.removeCallbacks(returned)
            if (opening) leftOwner = true else finish()
        }

        override fun onActivityResumed(activity: Activity) {
            if (activity === owner.get() && current === this && leftOwner) {
                main.postDelayed(returned, RETURN_MS)
            }
        }

        override fun onActivityDestroyed(activity: Activity) {
            if (activity === owner.get()) finish()
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit

        private fun refill() {
            if (refillScheduled) return
            refillScheduled = true
            main.postDelayed({
                owner.get()?.takeUnless { it.isFinishing || it.isDestroyed }?.let { preload(it, id) }
            }, REFILL_MS)
        }

        fun finish(error: String? = null) {
            if (current !== this) return
            current = null
            main.removeCallbacks(timeout)
            main.removeCallbacks(returned)
            application.unregisterActivityLifecycleCallbacks(this)
            destroy(ad)
            ad = null
            if (shown) refill()
            val target = listener
            listener = null
            if (error == null) target?.onClosed() else target?.onError(error)
        }
    }
}
