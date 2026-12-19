package com.tzh.ad.show

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.FrameLayout
import com.tzh.ad.csj.AdListener
import com.tzh.ad.csj.CsjAds
import com.tzh.ad.csj.CsjConfig
import com.tzh.ad.csj.RewardListener
import com.tzh.ad.csj.onMain

/** 兼容 1.0 的调用方式。新项目请使用 CsjAds，并通过 hasConsent 传入实时同意状态。 */
object AdUtil {
    /** 旧版入口由宿主在取得同意后调用。保留原来的聚合默认值。 */
    fun init(context: Context, appId: String, listener: InitListener? = null, useMediation: Boolean = true) {
        onMain {
            CsjAds.configure(CsjConfig(appId, hasConsent = { true }, useMediation = useMediation))
            CsjAds.initialize(context, { listener?.success() }, { listener?.fail() })
        }
    }

    fun showSpreadAd(splashId: String, view: FrameLayout, listener: MyAdListener, isGone: Boolean = false) =
        splash(splashId, view, listener, isGone, null, null)

    fun showSpreadAd(appId: String, splashId: String, ddId: String, view: FrameLayout,
                     listener: MyAdListener, isGone: Boolean = false) =
        splash(splashId, view, listener, isGone, appId, ddId)

    private fun splash(id: String, view: FrameLayout, listener: MyAdListener, hide: Boolean,
                       fallbackAppId: String?, fallbackId: String?) = onMain {
        if (hide) return@onMain listener.close()
        var context = view.context
        while (context is ContextWrapper && context !is Activity && context.baseContext !== context) {
            context = context.baseContext
        }
        val host = context as? Activity ?: return@onMain listener.onError()
        CsjAds.showSplash(host, view, id, object : AdListener {
            override fun onLoaded() = listener.loaded()
            override fun onClosed() = listener.close()
            override fun onError(message: String) = listener.onError()
        }, fallbackAppId, fallbackId)
    }

    @Deprecated("此历史入口未提供横幅广告")
    @Suppress("UNUSED_PARAMETER")
    fun showBannerAd(splashId: String, view: FrameLayout, isGone: Boolean = false) = Unit

    fun showRewardedVideoAd(activity: Activity, rewardId: String, listener: MyRewardedAdListener,
                            isGone: Boolean = false) {
        if (isGone) return onMain { listener.close() }
        CsjAds.showRewarded(activity, rewardId, object : RewardListener {
            override fun onShown() = listener.loaded()
            override fun onClosed() = listener.close()
            override fun onReward() = listener.onRewardArrived()
            override fun onError(message: String) = listener.onError(message)
        })
    }

    fun showFullScreenVideoAd(activity: Activity, codeId: String, isGone: Boolean = false) {
        if (!isGone) CsjAds.showInterstitial(activity, codeId)
    }

    interface MyAdListener {
        fun loaded()
        fun close()
        fun onAdTick(millisUnitFinished: Long)
        fun onError()
    }

    interface MyRewardedAdListener {
        fun loaded()
        fun close()
        fun onRewardArrived()
        fun onError(s: String)
    }

    interface InitListener {
        fun success()
        fun fail()
    }
}
