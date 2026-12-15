package com.nicobrailo.astrodock.mqtt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject

// The MQTT state record, broadcast on the device as well, for what works
// alongside AstroDock without being part of its main process: the wake word
// listener (wakeword/, in the process ":wakeword"), and any app signed with
// the same key. They get the whole record every time rather than events, so
// one that starts late, or misses a broadcast, is never left believing
// something stale: it asks for the record as it starts (StateRequestReceiver)
// and the next change brings it a new one. It goes out whether or not MQTT is
// set up, since nothing about it needs the broker.
//
// Both directions need PERMISSION, which only an app signed with AstroDock's
// key can hold: whether somebody is in the room is nobody else's business.
// The listener has its own copy of these names; keep them in step with
// wakeword/src/main/java/com/nicobrailo/astrodock/wakeword/AstroDockState.kt.
object StateBroadcast {
    const val ACTION_STATE = "com.nicobrailo.astrodock.action.STATE"
    const val ACTION_REQUEST_STATE = "com.nicobrailo.astrodock.action.REQUEST_STATE"
    // The record as JSON text, exactly as <prefix>state carries it
    const val EXTRA_STATE = "state"
    const val PERMISSION = "com.nicobrailo.astrodock.permission.STATE"
    // The other way, from the wake word listener: it is recording what is
    // said after the wake word (true), or that is over (false), with EXTRA_ID,
    // the id that the recording will have (a Long, one more for each wake
    // word). See Voice.
    const val ACTION_LISTENING = "com.nicobrailo.astrodock.action.LISTENING"
    const val EXTRA_LISTENING = "listening"
    // On the first, as the phrase is heard: whether the listener waits for
    // zmw_homeboard to confirm it (ACTION_VERDICT) before it chimes, while
    // the screen goes dark; a second, not verifying, follows if it does. The
    // first also has EXTRA_TRIGGER_PATH and EXTRA_SCORE, sent on with
    // on_wakeword/triggered.
    const val EXTRA_VERIFYING = "verifying"
    // To the listener: zmw_homeboard's verdict on recording EXTRA_ID's
    // trigger, and what it heard there
    const val ACTION_VERDICT = "com.nicobrailo.astrodock.action.WAKEWORD_VERDICT"
    const val EXTRA_ACCEPT = "accept"
    const val EXTRA_HEARD = "heard"
    // With EXTRA_LISTENING false: the error that stopped the recording,
    // zmw_homeboard's code (eg stt_timeout), or no_answer for no verdict in
    // time, which the overlay shows
    const val EXTRA_ERROR = "error"
    // A recording of what was said after the wake word, to send on (see
    // StateReporter.sendUtterance): a WAV file, deleted once sent. It also
    // means the listening is over.
    const val ACTION_UTTERANCE = "com.nicobrailo.astrodock.action.UTTERANCE"
    const val EXTRA_ID = "id"
    const val EXTRA_PATH = "path"
    const val EXTRA_DURATION_MILLIS = "duration_millis"
    const val EXTRA_END = "end"
    // The sound that made the wake word detector fire, a WAV file deleted
    // with the recording, and its score (a Float)
    const val EXTRA_TRIGGER_PATH = "trigger_path"
    const val EXTRA_SCORE = "score"
    // The wake word's settings changed, so the availability record may need
    // to say something else
    const val ACTION_WAKEWORD_SETTINGS = "com.nicobrailo.astrodock.action.WAKEWORD_SETTINGS"
    // Whether the wake word is switched on
    const val EXTRA_ENABLED = "enabled"

    fun send(context: Context, state: JSONObject) {
        val intent = Intent(ACTION_STATE).putExtra(EXTRA_STATE, state.toString())
        context.sendBroadcast(intent, PERMISSION)
    }
}

// Answers an app that has just started and wants the current record. The
// manifest only lets in senders holding StateBroadcast.PERMISSION.
class StateRequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != StateBroadcast.ACTION_REQUEST_STATE) return
        StateReporter.get(context).broadcastState()
    }
}
