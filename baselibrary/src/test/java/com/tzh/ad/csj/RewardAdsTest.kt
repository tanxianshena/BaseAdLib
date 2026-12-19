package com.tzh.ad.csj

import android.app.Application
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, instrumentedPackages = ["com.byazt"])
class RewardAdsTest {
    private val events = mutableListOf<String>()
    private val listener = object : RewardListener {
        override fun onLoaded() { events += "loaded" }
        override fun onShown() { events += "shown" }
        override fun onReward() { events += "reward" }
        override fun onClosed() { events += "closed" }
        override fun onError(message: String) { events += message }
    }

    private fun video() = RewardVerification(listener) { events += "released" }
    private fun advance(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)

    @Test
    fun lateSuccessfulRewardAfterCloseIsDeliveredOnce() {
        val ad = video()
        ad.ready()
        ad.started()
        ad.videoClosed()
        ad.verified(false)
        advance(2)
        assertEquals(listOf("loaded", "shown"), events)
        ad.verified(true)
        ad.verified(true)
        ad.videoClosed()
        advance(6)
        assertEquals(listOf("loaded", "shown", "released", "reward"), events)
    }

    @Test
    fun bothSdkCallbacksGrantOnceAndKeepPresentationLockedUntilClose() {
        val ad = video()
        ad.started()
        ad.started()
        ad.verified(true)
        ad.verified(true)
        assertEquals(listOf("shown", "reward"), events)
        ad.videoClosed()
        ad.failed("late error")
        assertEquals(listOf("shown", "reward", "released"), events)
    }

    @Test
    fun duplicateCloseDoesNotExtendGraceOrAffectNextPresentation() {
        val ad = video()
        ad.started()
        ad.verified(false)
        ad.videoClosed()
        advance(4)
        ad.videoClosed()
        advance(1)
        assertEquals(listOf("shown", "released", "closed"), events)
        events.clear()
        val next = video()
        next.started()
        ad.verified(true)
        next.failed("play error")
        next.verified(true)
        assertEquals(listOf("shown", "released", "play error"), events)
    }

    @Test
    fun cancelledOrFailedBeforeDisplayCannotGrant() {
        val cancelled = video()
        cancelled.verified(true)
        cancelled.videoClosed()
        cancelled.started()
        cancelled.verified(true)
        val failed = video()
        failed.failed("show error")
        failed.started()
        failed.verified(true)
        assertEquals(listOf("released", "closed", "released", "show error"), events)
    }

    @Test
    fun reorderedLoadsCannotExposeOrConsumeAnotherSlot() {
        val cache = RewardCache<String> { events += it }
        cache.select("a")
        cache.select("b")
        cache.put("a", "ad-a")
        assertNull(cache.peek())
        cache.put("b", "ad-b")
        assertNull(cache.take("c"))
        assertEquals("ad-b", cache.take("b"))
        assertNull(cache.take("b"))
        assertEquals("ad-a", cache.take("a"))
        advance(1_201)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun cacheExpiryAndClearReleaseOnlyUnusedAds() {
        val cache = RewardCache<String> { events += it }
        cache.select("a")
        cache.put("a", "expired")
        advance(1_199)
        assertEquals("expired", cache.peek())
        advance(1)
        assertNull(cache.take("a"))
        cache.put("b", "cleared")
        cache.clear()
        assertNull(cache.take("b"))
        advance(1_201)
        assertEquals(listOf("expired", "cleared"), events)
    }
}
