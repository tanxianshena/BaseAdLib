package com.tzh.ad.csj

/** One presentation, serialized on the main thread. Completion or closing alone never grants a reward. */
internal class RewardVerification(listener: RewardListener, private val release: () -> Unit) {
    private var listener: RewardListener? = listener
    private val timeout = Runnable { finish() }
    var shown = false
        private set
    private var granted = false
    private var closed = false

    fun ready() {
        listener?.onLoaded()
    }

    fun started() {
        if (shown || listener == null) return
        shown = true
        listener?.onShown()
    }

    fun verified(valid: Boolean) {
        val target = listener ?: return
        if (!shown || !valid || granted) return
        granted = true
        if (closed) finish()
        target.onReward()
    }

    fun videoClosed() {
        if (closed || listener == null) return
        closed = true
        // A verified reward can arrive after onAdClose or the host Activity is destroyed.
        if (!shown || granted) finish() else main.postDelayed(timeout, 5_000L)
    }

    fun failed(message: String) {
        if (!closed) finish(message)
    }

    private fun finish(error: String? = null) {
        val target = listener ?: return
        listener = null
        main.removeCallbacks(timeout)
        release()
        if (!granted) {
            if (error == null) target.onClosed() else target.onError(error)
        }
    }
}
