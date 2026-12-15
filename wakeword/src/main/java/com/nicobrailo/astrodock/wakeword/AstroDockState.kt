package com.nicobrailo.astrodock.wakeword

import android.util.Log
import org.json.JSONException
import org.json.JSONObject

// What AstroDock broadcasts about the device: its MQTT state record, sent on
// the device as well (app/.../mqtt/StateBroadcast.kt, whose names these must
// match). The listener is part of AstroDock, but in a process of its own, and
// this is all it knows of the rest. Only the parts it goes by are kept.
data class AstroDockState(
    // Whether somebody is in the room: from the Portal's camera, or a guess
    // from the screen on a device whose log AstroDock can't read. Null while
    // the camera can't see.
    val occupied: Boolean?,
    // privacy, lens_covered, sleep or unknown while the camera can't see
    val blindReason: String?,
    // AstroDock's pictures are on screen: the screen is on, no other app is
    // in front and the night cover is down
    val slideshowActive: Boolean,
    // idle, outgoing, incoming or in_call
    val callState: String,
    val nightApplies: Boolean,
) {
    companion object {
        const val ASTRODOCK_PACKAGE = "com.nicobrailo.astrodock"
        const val ACTION_STATE = "com.nicobrailo.astrodock.action.STATE"
        const val ACTION_REQUEST_STATE = "com.nicobrailo.astrodock.action.REQUEST_STATE"
        const val EXTRA_STATE = "state"
        // The other way: the wake word was heard and what follows is being
        // recorded (true), or that is over (false), for the slideshow to show.
        // With EXTRA_ID, the id that the recording will have, a Long that goes
        // up by one with every wake word. The first, as the phrase is heard,
        // also has EXTRA_TRIGGER_PATH and EXTRA_SCORE, for AstroDock to send
        // on, and EXTRA_VERIFYING true if it waits for zmw_homeboard to say
        // the phrase was really said (ACTION_VERDICT): the screen goes dark,
        // and a second, with EXTRA_VERIFYING false, follows if it was.
        const val ACTION_LISTENING = "com.nicobrailo.astrodock.action.LISTENING"
        const val EXTRA_LISTENING = "listening"
        const val EXTRA_VERIFYING = "verifying"
        // The other way again, from AstroDock: whether zmw_homeboard heard
        // the wake word in recording EXTRA_ID's trigger (EXTRA_ACCEPT), and
        // what it heard there (EXTRA_HEARD, for the log), or, with
        // EXTRA_ERROR, that it couldn't check (its code, eg stt_timeout).
        // EXTRA_ERROR also goes with a false EXTRA_LISTENING that ends a
        // recording for that reason, or for no verdict in time (no_answer),
        // for AstroDock to show.
        const val ACTION_VERDICT = "com.nicobrailo.astrodock.action.WAKEWORD_VERDICT"
        const val EXTRA_ACCEPT = "accept"
        const val EXTRA_HEARD = "heard"
        const val EXTRA_ERROR = "error"
        // What was said after the wake word, recorded, for AstroDock to send
        // on to zmw_homeboard: a WAV file in UTTERANCES_DIR, under filesDir,
        // which both processes can read, being one app. AstroDock deletes it
        // once sent. It also ends the listening, as a false EXTRA_LISTENING
        // would.
        const val ACTION_UTTERANCE = "com.nicobrailo.astrodock.action.UTTERANCE"
        const val EXTRA_ID = "id"
        const val EXTRA_PATH = "path"
        const val EXTRA_DURATION_MILLIS = "duration_millis"
        // Why the recording ended: silence or too_long (Utterance.End)
        const val EXTRA_END = "end"
        // The 2s before the wake word was heard, which made the detector
        // fire, as a WAV file next to the recording, and its score (a Float)
        const val EXTRA_TRIGGER_PATH = "trigger_path"
        const val EXTRA_SCORE = "score"
        const val UTTERANCES_DIR = "utterances"
        // The settings changed, for AstroDock to say whether it listens in
        // its availability record (WakewordSettings.enabledOnDisk)
        const val ACTION_SETTINGS_CHANGED = "com.nicobrailo.astrodock.action.WAKEWORD_SETTINGS"
        const val EXTRA_ENABLED = "enabled"
        // Signature level, declared by AstroDock
        const val PERMISSION = "com.nicobrailo.astrodock.permission.STATE"

        private const val TAG = "AstroDockState"

        // Null for a record that can't be read, which is then as good as none
        fun parse(text: String?): AstroDockState? {
            if (text == null) return null
            return try {
                val json = JSONObject(text)
                val occupancy = json.optJSONObject("occupancy")
                val slideshow = json.optJSONObject("slideshow")
                val call = json.optJSONObject("call")
                val night = json.optJSONObject("night")
                AstroDockState(
                    occupied = occupancy?.let { if (it.isNull("occupied")) null else it.optBoolean("occupied") },
                    blindReason = occupancy?.let { if (it.isNull("blind_reason")) null else it.optString("blind_reason") },
                    slideshowActive = slideshow?.optBoolean("active") ?: false,
                    callState = call?.optString("state", "idle") ?: "idle",
                    nightApplies = night?.optBoolean("applies") ?: false,
                )
            } catch (e: JSONException) {
                Log.w(TAG, "Can't read AstroDock's state", e)
                null
            }
        }
    }
}
