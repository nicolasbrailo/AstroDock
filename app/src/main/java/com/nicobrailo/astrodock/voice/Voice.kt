package com.nicobrailo.astrodock.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.nicobrailo.astrodock.mqtt.StateBroadcast
import com.nicobrailo.astrodock.mqtt.StateReporter
import java.io.File

// The request in progress from the wake word to its answer (VoiceSession),
// which whichever slideshow is on screen shows over the pictures. Kept here
// rather than in a slideshow, since the home screen and the screensaver hand
// over in the middle of it. The wake word listener (wakeword/, in the process
// ":wakeword") says when it starts listening and hands over the recording;
// StateReporter tells zmw_homeboard of both, and brings back the replies.
//
// Used on the main thread.
object Voice {
    private const val TAG = "Voice"

    private val session = VoiceSession()
    private val listeners = mutableSetOf<(VoiceSession.Shown?) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { update { session.expire(it) } }

    // What is on screen now. A deadline may have passed without expire
    // running, since a delay posted to a Handler doesn't count the time the
    // CPU sleeps, so a slideshow appearing as the screen wakes would show a
    // stage that is over
    val shown: VoiceSession.Shown?
        get() {
            update { session.expire(it) }
            return session.shown
        }

    // The wake word was heard, and recording id started
    fun listening(context: Context, id: Long) {
        StateReporter.get(context).sendWakewordTriggered(id)
        update { session.listening(it) }
    }

    fun stopped() = update { session.stopped() }

    // A recording to send on, with the sound that made the wake word fire.
    // The files are deleted whether or not they could be.
    fun utterance(context: Context, id: Long, file: File, trigger: File?, score: Float, durationMillis: Long, end: String) {
        val sent = StateReporter.get(context).sendUtterance(id, file, trigger, score, durationMillis, end)
        update { if (sent) session.sent(id, it) else session.notSent(it) }
    }

    fun processing(id: Long) = update {
        if (!session.processing(id, it)) Log.i(TAG, "Dropping processing of $id: not the request on screen")
    }

    fun transcription(id: Long, text: String) = update {
        if (!session.transcription(id, text, it)) Log.i(TAG, "Dropping the transcription of $id: not the request on screen")
    }

    fun result(id: Long, message: String) = update {
        if (!session.result(id, message, it)) Log.i(TAG, "Dropping the result of $id: not the request on screen")
    }

    fun addListener(listener: (VoiceSession.Shown?) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (VoiceSession.Shown?) -> Unit) {
        listeners -= listener
    }

    private inline fun update(change: (Long) -> Unit) {
        val before = session.shown
        change(SystemClock.elapsedRealtime())
        reschedule()
        if (session.shown != before) notifyListeners()
    }

    // As a delay, not postAtTime: the deadlines are elapsedRealtime(), which
    // counts the time the CPU sleeps, and postAtTime takes uptimeMillis(),
    // which doesn't. On a Portal Go, which sleeps with the screen off, the
    // two are hours apart, and a transcription stayed on screen for good
    // (2026-11-29); a Portal+ never sleeps, so they agree there.
    private fun reschedule() {
        main.removeCallbacks(expire)
        session.deadline?.let { main.postDelayed(expire, maxOf(0L, it - SystemClock.elapsedRealtime())) }
    }

    private fun notifyListeners() {
        val shown = session.shown
        // A copy, since a listener may remove itself
        listeners.toList().forEach { it(shown) }
    }
}

// Takes the wake word listener's broadcasts, which only this app's processes
// send
class VoiceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            StateBroadcast.ACTION_LISTENING ->
                if (intent.getBooleanExtra(StateBroadcast.EXTRA_LISTENING, false)) {
                    Voice.listening(context, intent.getLongExtra(StateBroadcast.EXTRA_ID, 0))
                } else {
                    Voice.stopped()
                }
            StateBroadcast.ACTION_UTTERANCE -> {
                val id = intent.getLongExtra(StateBroadcast.EXTRA_ID, 0)
                val path = intent.getStringExtra(StateBroadcast.EXTRA_PATH) ?: return
                Voice.utterance(
                    context, id, File(path),
                    intent.getStringExtra(StateBroadcast.EXTRA_TRIGGER_PATH)?.let { File(it) },
                    intent.getFloatExtra(StateBroadcast.EXTRA_SCORE, Float.NaN),
                    intent.getLongExtra(StateBroadcast.EXTRA_DURATION_MILLIS, 0),
                    intent.getStringExtra(StateBroadcast.EXTRA_END) ?: "",
                )
            }
            StateBroadcast.ACTION_WAKEWORD_SETTINGS ->
                StateReporter.get(context).wakewordChanged(intent.getBooleanExtra(StateBroadcast.EXTRA_ENABLED, false))
        }
    }
}
