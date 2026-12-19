package com.tzh.ad.csj

import android.app.Application
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, instrumentedPackages = ["com.byazt"])
class CsjInitializerTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val config = CsjConfig("example", { true })
    private val calls = mutableListOf<(String?) -> Unit>()
    private val results = mutableListOf<String?>()
    private val sdk = CsjInitializer { _, _, callback -> calls.add(callback) }

    @Test fun joinsInitializationAndRejectsAnotherIdentity() {
        repeat(2) { sdk.ensure(context, config, results::add) }
        assertEquals(1, calls.size)
        calls.single()(null)
        sdk.ensure(context, config, results::add)
        assertEquals(listOf(null, null, null), results)
        sdk.ensure(context, CsjConfig("other", { true }), results::add)
        assertNotNull(results.last())
        assertFalse(sdk.compatible(CsjConfig("example", { true }, useMediation = true)))
        assertEquals(1, calls.size)
    }

    @Test fun lateSuccessDoesNotCompleteRetry() {
        sdk.ensure(context, config, results::add)
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.SECONDS)
        assertNotNull(results.single())
        sdk.ensure(context, config, results::add)
        calls.first()(null)
        assertEquals(1, results.size)
        calls[1]("network")
        sdk.ensure(context, config, results::add)
        calls[2](null)
        assertEquals(listOf("network", null), results.drop(1))
    }

    @Test fun policyAndConsentBlockLoadingBeforeSdkStart() {
        var consent = false
        CsjAds.configure(CsjConfig("example", { consent }, { _, slot -> slot == "enabled" }))
        CsjAds.preloadRewarded(context, "enabled", results::add)
        consent = true
        CsjAds.preloadInterstitial(context, "disabled", results::add)
        CsjAds.preloadRewarded(context, "", results::add)
        assertEquals(3, results.size)
        assertTrue(results.all { !it.isNullOrBlank() })
        assertTrue(CsjAds.allowed(AdFormat.SPLASH, "enabled"))
        consent = false
        assertFalse(CsjAds.allowed(AdFormat.SPLASH, "enabled"))
    }
}
