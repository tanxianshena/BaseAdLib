package com.tzh.ad.csj

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.bytedance.sdk.openadsdk.AdSlot
import com.bytedance.sdk.openadsdk.CSJAdError
import com.bytedance.sdk.openadsdk.CSJSplashAd
import com.bytedance.sdk.openadsdk.TTAdNative
import com.bytedance.sdk.openadsdk.TTAdSdk
import com.bytedance.sdk.openadsdk.mediation.MediationConstant
import com.bytedance.sdk.openadsdk.mediation.ad.MediationAdSlot
import com.bytedance.sdk.openadsdk.mediation.ad.MediationSplashRequestInfo

internal object SplashAds {
    private const val SDK_TIMEOUT_MS = 3_500
    private const val LOAD_TIMEOUT_MS = 5_000L
    private const val TOTAL_TIMEOUT_MS = 10_000L
    private val active = mutableSetOf<FrameLayout>()

    fun show(
        activity: Activity,
        container: FrameLayout,
        id: String,
        listener: AdListener,
        fallbackAppId: String? = null,
        fallbackId: String? = null
    ) {
        if (!active.add(container)) {
            listener.onError("该容器已有开屏广告请求")
            return
        }
        Request(activity, container, id, listener, fallbackAppId, fallbackId).start()
    }

    private class Request(
        val activity: Activity,
        val container: FrameLayout,
        val id: String,
        val listener: AdListener,
        val fallbackAppId: String?,
        val fallbackId: String?
    ) : TTAdNative.CSJSplashAdListener, CSJSplashAd.SplashAdListener, View.OnAttachStateChangeListener {
        private var finished = false
        private var shown = false
        private var ad: CSJSplashAd? = null
        private var mounted: View? = null
        private val load = Runnable { loadWhenReady() }
        private val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleLoad() }
        private val loadTimeout = Runnable { finish("开屏广告加载超时") }
        private val totalTimeout = Runnable { finish(if (shown) null else "开屏广告展示超时") }

        fun start() {
            container.addOnAttachStateChangeListener(this)
            container.addOnLayoutChangeListener(layout)
            // 启动页可以在首帧布局前调用。计时从请求开始，容器未挂载也不会无限等待。
            main.postDelayed(loadTimeout, LOAD_TIMEOUT_MS)
            main.postDelayed(totalTimeout, TOTAL_TIMEOUT_MS)
            scheduleLoad()
        }

        private fun scheduleLoad() {
            main.removeCallbacks(load)
            main.post(load)
        }

        private fun canPresent() = container.isAttachedToWindow && container.windowVisibility == View.VISIBLE &&
            usable(activity) && CsjAds.allowed(AdFormat.SPLASH, id)

        private fun loadWhenReady() {
            if (finished) return
            if (activity.isFinishing || activity.isDestroyed) return finish()
            if (!container.isAttachedToWindow || container.width <= 0 || container.height <= 0) return
            container.removeOnLayoutChangeListener(layout)
            runCatching {
                if (!canPresent()) return finish()
                val density = container.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
                val slot = AdSlot.Builder()
                    .setCodeId(id)
                    .setImageAcceptedSize(container.width, container.height)
                    .setExpressViewAcceptedSize(container.width / density, container.height / density)
                if (!fallbackAppId.isNullOrBlank() && !fallbackId.isNullOrBlank()) {
                    // GroMore 主广告位与穿山甲 ADN 兜底广告位分别传入。
                    val fallback = object : MediationSplashRequestInfo(
                        MediationConstant.ADN_PANGLE, fallbackId, fallbackAppId, ""
                    ) {}
                    slot.setMediationAdSlot(
                        MediationAdSlot.Builder().setMediationSplashRequestInfo(fallback).build()
                    )
                }
                TTAdSdk.getAdManager().createAdNative(activity)
                    .loadSplashAd(slot.build(), this, SDK_TIMEOUT_MS)
            }.onFailure { finish("开屏广告请求失败") }
        }

        override fun onSplashLoadSuccess(value: CSJSplashAd?) = onMain {
            if (finished) release(value) else if (ad == null) ad = value
        }

        override fun onSplashLoadFail(error: CSJAdError?) = onMain {
            if (mounted == null) finish(error?.msg?.takeIf { it.isNotBlank() } ?: "开屏广告加载失败")
        }

        override fun onSplashRenderFail(value: CSJSplashAd?, error: CSJAdError?) = onMain {
            if (finished || mounted != null) return@onMain
            if (ad == null) ad = value
            finish(error?.msg?.takeIf { it.isNotBlank() } ?: "开屏广告渲染失败")
        }

        override fun onSplashRenderSuccess(value: CSJSplashAd?) = onMain {
            if (finished) return@onMain release(value)
            if (mounted != null) return@onMain
            if (value == null) return@onMain finish("开屏广告为空")
            ad = value
            runCatching {
                if (!canPresent()) return@onMain finish()
                val view = value.splashView ?: return@onMain finish("开屏广告视图为空")
                value.setSplashAdListener(this)
                if (finished) return@onMain
                mounted = view
                listener.onLoaded()
                // 宿主回调可能关闭页面或改变投放开关。
                if (finished || !canPresent()) return@onMain finish()
                (view.parent as? ViewGroup)?.removeView(view)
                container.addView(view)
                main.removeCallbacks(loadTimeout)
            }.onFailure { finish("开屏广告展示失败") }
        }

        override fun onSplashAdShow(value: CSJSplashAd?) = onMain {
            if (finished || shown || mounted == null) return@onMain
            shown = true
            runCatching { listener.onShown() }
        }

        override fun onSplashAdClick(value: CSJSplashAd?) = Unit
        override fun onSplashAdClose(value: CSJSplashAd?, reason: Int) = onMain { finish() }
        override fun onViewAttachedToWindow(view: View) = scheduleLoad()
        override fun onViewDetachedFromWindow(view: View) = finish()

        private fun release(value: CSJSplashAd?) {
            runCatching { value?.mediationManager?.destroy() }
        }

        private fun finish(error: String? = null) {
            if (finished) return
            finished = true
            main.removeCallbacks(load)
            main.removeCallbacks(loadTimeout)
            main.removeCallbacks(totalTimeout)
            container.removeOnLayoutChangeListener(layout)
            container.removeOnAttachStateChangeListener(this)
            active.remove(container)
            runCatching { mounted?.let { if (it.parent === container) container.removeView(it) } }
            mounted = null
            release(ad)
            ad = null
            if (error == null) listener.onClosed() else listener.onError(error)
        }
    }
}
