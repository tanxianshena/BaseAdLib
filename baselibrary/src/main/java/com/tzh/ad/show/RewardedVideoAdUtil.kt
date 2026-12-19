package com.tzh.ad.show

import android.app.Activity
import android.os.Looper
import com.bytedance.sdk.openadsdk.TTRewardVideoAd
import com.tzh.ad.csj.CsjAds
import com.tzh.ad.csj.RewardAds
import com.tzh.ad.csj.onMain

/** 兼容旧版激励入口，与 CsjAds 使用相同的按广告位隔离的缓存。 */
object RewardedVideoAdUtil {
    @Deprecated("请使用 preloadRewarded 和 showRewarded。只支持赋 null 清理缓存。")
    var mRewardVideoAd: TTRewardVideoAd?
        get() = if (Looper.myLooper() == Looper.getMainLooper()) RewardAds.peek() else null
        set(value) {
            // Externally supplied ads cannot be matched to a placement or consent state.
            if (value == null) onMain { RewardAds.clearCache() }
        }

    fun loadRewardedVideoAd(activity: Activity, rewardId: String, listener: AdUtil.MyRewardedAdListener,
                            isShow: Boolean = false) {
        if (isShow) showRewardedVideoAd(activity, rewardId, listener)
        else CsjAds.preloadRewarded(activity, rewardId, listener::onError)
    }

    fun showRewardedVideoAd(activity: Activity, rewardId: String, listener: AdUtil.MyRewardedAdListener) =
        AdUtil.showRewardedVideoAd(activity, rewardId, listener)
}
