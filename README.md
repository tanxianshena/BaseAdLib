# BaseAdLib 穿山甲

`baselibrary` 封装穿山甲开屏、激励视频和插屏，支持普通广告位和可选 GroMore 开屏兜底。业务应用负责获取 ID、隐私同意、付费权益、展示频次和奖励入账。库不请求业务后台。

## 引入

在 AdLib 根目录使用 JDK 17 或更新版本执行以下命令，生成 AAR 和本地 Maven 仓库。

```powershell
.\gradlew.bat :baselibrary:assembleRelease :baselibrary:publishReleasePublicationToLocalBuildRepository
```

在接入项目的 `settings.gradle.kts` 中添加仓库。示例使用本机生成的版本，可把仓库目录打包带到其他机器。

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("G:/StudioProjects/AdLib/baselibrary/build/repo") }
        maven { url = uri("https://artifact.bytedance.com/repository/pangle") }
    }
}
```

在应用模块的 `build.gradle.kts` 添加依赖。Android 最低 API 24，使用 Java 17。

```kotlin
dependencies {
    implementation("com.github.tanxianshena:BaseAdLib:1.1.0-SNAPSHOT")
}
```

仓库地址为 [tanxianshena/BaseAdLib](https://github.com/tanxianshena/BaseAdLib)。新版本推送并打标签后，可将本地仓库替换为 `https://jitpack.io`，版本号改为对应的标签。已发布的旧版 `v1.0.0` 不包含新接口。

默认传递依赖穿山甲 `com.pangle_beta.cn:mediation-sdk:7.8.1.4`。如果宿主已自带兼容的穿山甲 AAR，须在上述 implementation 依赖块中添加 `exclude(group = "com.pangle_beta.cn", module = "mediation-sdk")`，确保最终 APK 只包含一套 SDK。单独引入本库 AAR 时需由宿主提供穿山甲和 AndroidX 依赖。

## 配置

```kotlin
import com.tzh.ad.csj.*

CsjAds.configure(
    CsjConfig(
        appId = config.appId,
        hasConsent = { privacy.hasConsent() },
        canShow = { format, id ->
            // 读取当前配置，防止广告加载期间换位、关停或权益变化。
            policy.isEnabled(format, id) &&
                (format != AdFormat.SPLASH || !account.splashExempt)
        }
    )
)
```

上例中 `config`、`privacy`、`policy` 和 `account` 是宿主自己的数据来源。这些回调在主线程执行，使用应用级对象，避免持有 Activity 或阻塞网络请求。按需传入 `privacyController` 和 `useMediation`，后者默认关闭。

配置本身不启动 SDK。首次请求会自动初始化，同时到达的请求共用一次初始化。也可在用户同意后调用 `CsjAds.initialize(applicationContext)` 预热。初始化失败后下次请求可重试。已经启动 SDK 的进程如需变更应用 ID 或聚合模式，须在下次冷启动启用。

## 展示

以下代码在 Activity 中使用。开屏容器为专用 FrameLayout，宿主在关闭或失败时进入主页。

```kotlin
CsjAds.showSplash(this, container, splashId, object : AdListener {
    override fun onShown() { recordImpression() }
    override fun onClosed() { enterHomeOnce() }
    override fun onError(message: String) { enterHomeOnce() }
})
```

主动观看激励视频时仅在 `onReward` 发放奖励。验证成功可能早于或晚于关闭回调。关闭后最多等待 5 秒，一个请求至多发放一次。未获奖励时才回调 `onClosed` 或 `onError`。发奖逻辑应独立于页面是否存活。

```kotlin
CsjAds.preloadRewarded(applicationContext, rewardId) // 可选
CsjAds.showRewarded(this, rewardId, object : RewardListener {
    override fun onReward() { grantReward() }
    override fun onClosed() { resetButton() }
    override fun onError(message: String) { showFailure(message) }
})
```

插屏支持独立预加载和展示，预加载不会自动播放。

```kotlin
CsjAds.preloadInterstitial(applicationContext, interstitialId)
CsjAds.showInterstitial(this, interstitialId, object : AdListener {
    override fun onShown() { recordImpression() }
    override fun onError(message: String) { showFailure(message) }
})
```

## 旧接口

`com.tzh.ad.show.AdUtil` 和 `RewardedVideoAdUtil` 保留原方法签名。旧入口须在用户同意后调用 `AdUtil.init`，保留旧版默认开启聚合的行为。请在同一应用选择一种配置入口。激励缓存已按广告位隔离，旧属性 `mRewardVideoAd` 只支持读取最近广告位和赋空清理，不接收外部广告对象。

穿山甲常用混淆规则已随 AAR 提供。发版前应在真机验证授权、前后台切换、各类广告位与实际奖励到账。

<details>
<summary>历史项目的额外混淆规则参考</summary>

```proguard
# 倍孜混淆
-dontwarn com.beizi.fusion.**
-dontwarn com.beizi.ad.**
-keep class com.beizi.fusion.** {*; }
-keep class com.beizi.ad.** {*; }

-keep class com.qq.e.** {
public protected *;
}

-keepattributes Exceptions,InnerClasses,Signature,Deprecated,SourceFile,LineNumberTable,*Annotation*,EnclosingMethod

-dontwarn  org.apache.**

# 百度广告渠道混淆
-dontwarn com.baidu.mobads.sdk.api.**
-keepclassmembers class * extends android.app.Activity {
public void *(android.view.View);
}

-keepclassmembers enum * {
public static **[] values();
public static ** valueOf(java.lang.String);
}

-keep class com.baidu.mobads.** { *; }
-keep class com.style.widget.** {*;}
-keep class com.component.** {*;}
-keep class com.baidu.ad.magic.flute.** {*;}
-keep class com.baidu.mobstat.forbes.** {*;}

# 穿山甲广告渠道混淆
-keepclassmembers class * {
*** getContext(...);
*** getActivity(...);
*** getResources(...);
*** startActivity(...);
*** startActivityForResult(...);
*** registerReceiver(...);
*** unregisterReceiver(...);
*** query(...);
*** getType(...);
*** insert(...);
*** delete(...);
*** update(...);
*** call(...);
*** setResult(...);
*** startService(...);
*** stopService(...);
*** bindService(...);
*** unbindService(...);
*** requestPermissions(...);
*** getIdentifier(...);
}

-keep class com.bytedance.pangle.** {*;}
-keep class com.bytedance.sdk.openadsdk.** { *; }
-keep class com.bytedance.frameworks.** { *; }

-keep class ms.bd.c.Pgl.**{*;}
-keep class com.bytedance.mobsec.metasec.ml.**{*;}

-keep class com.ss.android.**{*;}

-keep class com.bytedance.embedapplog.** {*;}
-keep class com.bytedance.embed_dr.** {*;}

-keep class com.bykv.vk.** {*;}


# 快手广告渠道混淆
-keep class org.chromium.** {*;}
-keep class org.chromium.** { *; }
-keep class aegon.chrome.** { *; }
-keep class com.kwai.**{ *; }
-dontwarn com.kwai.**
-dontwarn com.kwad.**
-dontwarn com.ksad.**
-dontwarn aegon.chrome.**

# GroMore混淆
-keep class bykvm*.**
-keep class com.bytedance.msdk.adapter.**{ public *; }
-keep class com.bytedance.msdk.api.** {
public *;
}
-keep class com.bytedance.msdk.base.TTBaseAd{*;}
-keep class com.bytedance.msdk.adapter.TTAbsAdLoaderAdapter{
public *;
protected <fields>;
}

# MTG混淆
-keep class com.mbridge.** {*; }
-keep interface com.mbridge.** {*; }
-dontwarn com.mbridge.**
-keep class **.R$* { public static final int mbridge*; }

#视频播发
-keep public class cn.jzvd.JZMediaSystem {*; }
-keep public class cn.jzvd.demo.CustomMedia.CustomMedia {*; }
-keep public class cn.jzvd.demo.CustomMedia.JZMediaIjk {*; }
-keep public class cn.jzvd.demo.CustomMedia.JZMediaSystemAssertFolder {*; }

-keep class tv.danmaku.ijk.media.player.** {*; }
-dontwarn tv.danmaku.ijk.media.player.*
-keep interface tv.danmaku.ijk.media.player.** { *; }

#一键登录
-dontwarn com.cmic.sso.sdk.**
-keep class com.cmic.sso.**{*;}
-dontwarn com.sdk.**
-keep class com.sdk.** { *;}
-keep class cn.com.chinatelecom.account.**{*;}
-keep public class * extends android.view.View
-keep class com.netease.nis.quicklogin.entity.**{*;}
-keep class com.netease.nis.quicklogin.listener.**{*;}
-keep class com.netease.nis.quicklogin.QuickLogin{
public <methods>;
public <fields>;
}
-keep class com.netease.nis.quicklogin.helper.UnifyUiConfig{*;}
-keep class com.netease.nis.quicklogin.helper.UnifyUiConfig$Builder{
public <methods>;
public <fields>;
}
-keep class com.netease.nis.quicklogin.utils.LoginUiHelper$CustomViewListener{
public <methods>;
public <fields>;
}
-keep class com.netease.nis.basesdk.**{
public *;
protected *;
}
```
</details>
