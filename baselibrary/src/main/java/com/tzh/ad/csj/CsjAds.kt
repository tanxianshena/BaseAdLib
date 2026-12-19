package com.tzh.ad.csj

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.bytedance.sdk.openadsdk.TTAdConfig
import com.bytedance.sdk.openadsdk.TTAdConstant
import com.bytedance.sdk.openadsdk.TTAdSdk
import com.bytedance.sdk.openadsdk.TTCustomController

enum class AdFormat { SPLASH, REWARDED, INTERSTITIAL }

/** Use application-scoped callbacks. They run on the main thread before loading and presentation. */
class CsjConfig(
    val appId: String,
    val hasConsent: () -> Boolean,
    val canShow: (AdFormat, String) -> Boolean = { _, _ -> true },
    val useMediation: Boolean = false,
    val privacyController: TTCustomController? = null
)

interface AdListener {
    fun onLoaded() {}
    fun onShown() {}
    fun onClosed() {}
    fun onError(message: String) {}
}

interface RewardListener : AdListener {
    /** A verified reward is terminal. onClosed means no reward was received. */
    fun onReward()
}

internal val main by lazy { Handler(Looper.getMainLooper()) }
internal fun onMain(action: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post { action() }
}

internal fun usable(activity: Activity): Boolean =
    !activity.isFinishing && !activity.isDestroyed &&
        (if (activity is LifecycleOwner) activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
         else activity.window?.decorView?.windowVisibility == android.view.View.VISIBLE)

/** One Pangle identity per process. Configuration alone never starts the SDK. */
object CsjAds {
    private var config: CsjConfig? = null
    private val sdk = CsjInitializer()

    @JvmStatic
    fun configure(options: CsjConfig) = onMain { config = options }

    @JvmStatic @JvmOverloads
    fun initialize(context: Context, onReady: () -> Unit = {}, onError: (String) -> Unit = {}) =
        onMain { prepare(context, onError, onReady) }

    private fun prepare(context: Context, error: (String) -> Unit, ready: () -> Unit) {
        val options = config
        when {
            options == null || options.appId.isBlank() -> error("请先配置穿山甲应用 ID")
            !consented(options) -> error("请先同意隐私协议")
            else -> sdk.ensure(context.applicationContext, options) { failure ->
                val current = config
                when {
                    failure != null -> error(failure)
                    current == null || !sdk.matches(current) -> error("广告配置已更改，请重新启动应用")
                    !consented(current) -> error("请先同意隐私协议")
                    else -> ready()
                }
            }
        }
    }

    private fun consented(options: CsjConfig) = runCatching(options.hasConsent).getOrDefault(false)

    internal fun allowed(format: AdFormat, id: String): Boolean {
        val current = config ?: return false
        return id.isNotBlank() && consented(current) && sdk.compatible(current) &&
            runCatching { current.canShow(format, id) }.getOrDefault(false)
    }

    private fun request(
        context: Context, format: AdFormat, id: String, listener: AdListener?, error: (String) -> Unit,
        load: () -> Unit
    ) = onMain {
        val options = config
        when {
            context is Activity && (context.isFinishing || context.isDestroyed) -> listener?.onClosed()
            id.isBlank() -> error("广告位 ID 不能为空")
            options == null -> error("请先配置穿山甲应用 ID")
            !sdk.compatible(options) -> error("广告配置已更改，请重新启动应用")
            !consented(options) -> error("请先同意隐私协议")
            !allowed(format, id) -> if (listener != null) listener.onClosed() else error("该广告位已关闭")
            else -> {
                var done = false
                val timeout = Runnable {
                    done = true
                    error("开屏广告初始化超时")
                }
                if (format == AdFormat.SPLASH) main.postDelayed(timeout, 4_000L)
                prepare(context, { message ->
                    main.removeCallbacks(timeout)
                    if (!done) error(message)
                }) {
                    main.removeCallbacks(timeout)
                    if (!done) {
                        if (listener != null && (!allowed(format, id) ||
                                (format != AdFormat.SPLASH && context is Activity && !usable(context)))) listener.onClosed()
                        else if (listener == null && !allowed(format, id)) error("该广告位已关闭")
                        else load()
                    }
                }
            }
        }
    }

    @JvmStatic @JvmOverloads
    fun showSplash(activity: Activity, container: FrameLayout, id: String, listener: AdListener,
                   fallbackAppId: String? = null, fallbackId: String? = null) =
        request(activity, AdFormat.SPLASH, id, listener, listener::onError) {
            SplashAds.show(activity, container, id, listener, fallbackAppId, fallbackId)
        }

    @JvmStatic @JvmOverloads
    fun preloadRewarded(context: Context, id: String, onError: (String) -> Unit = {}) =
        request(context.applicationContext, AdFormat.REWARDED, id, null, onError) {
            RewardAds.preload(context.applicationContext, id, onError)
        }

    @JvmStatic
    fun showRewarded(activity: Activity, id: String, listener: RewardListener) =
        request(activity, AdFormat.REWARDED, id, listener, listener::onError) {
            RewardAds.show(activity, id, listener)
        }

    @JvmStatic @JvmOverloads
    fun preloadInterstitial(context: Context, id: String, onError: (String) -> Unit = {}) =
        request(context.applicationContext, AdFormat.INTERSTITIAL, id, null, onError) {
            InterstitialAds.preload(context.applicationContext, id, onError)
        }

    @JvmStatic @JvmOverloads
    fun showInterstitial(activity: Activity, id: String, listener: AdListener = object : AdListener {}) =
        request(activity, AdFormat.INTERSTITIAL, id, listener, listener::onError) {
            InterstitialAds.show(activity, id, listener)
        }
}

/** All state is serialized on the main thread. An old start callback cannot complete a later retry. */
internal class CsjInitializer(
    private val startSdk: (Context, CsjConfig, (String?) -> Unit) -> Unit = ::startPangle
) {
    private var identity: Pair<String, Boolean>? = null
    private var ready = false
    private var running: Any? = null
    private val pending = mutableListOf<(String?) -> Unit>()

    fun matches(config: CsjConfig) = identity == (config.appId to config.useMediation)
    fun compatible(config: CsjConfig) = identity == null || matches(config)

    fun ensure(context: Context, config: CsjConfig, result: (String?) -> Unit) {
        if (!compatible(config)) return result("广告配置已更改，请重新启动应用")
        if (ready) return result(null)
        pending.add(result)
        if (running != null) return
        identity = config.appId to config.useMediation
        val token = Any()
        running = token
        lateinit var timeout: Runnable
        fun complete(failure: String?) {
            if (running !== token) return
            running = null
            ready = failure == null
            main.removeCallbacks(timeout)
            val callbacks = pending.toList()
            pending.clear()
            callbacks.forEach { callback ->
                try { callback(failure) } catch (e: Exception) {
                    android.util.Log.w("CsjAds", "广告初始化回调异常", e)
                }
            }
        }
        timeout = Runnable { complete("穿山甲初始化超时，请重试") }
        main.postDelayed(timeout, 15_000L)
        try {
            startSdk(context, config) { failure -> onMain { complete(failure) } }
        } catch (_: Exception) {
            complete("穿山甲初始化失败，请重试")
        } catch (_: LinkageError) {
            complete("穿山甲 SDK 依赖不可用")
        }
    }
}

private fun startPangle(context: Context, options: CsjConfig, complete: (String?) -> Unit) {
    val builder = TTAdConfig.Builder().appId(options.appId).allowShowNotify(true)
        .directDownloadNetworkType(TTAdConstant.NETWORK_STATE_WIFI)
        .supportMultiProcess(true).useMediation(options.useMediation)
    options.privacyController?.let { builder.customController(it) }
    TTAdSdk.init(context, builder.build())
    TTAdSdk.start(object : TTAdSdk.Callback {
        override fun success() = complete(null)
        override fun fail(code: Int, msg: String?) = complete("穿山甲初始化失败（$code）")
    })
}
