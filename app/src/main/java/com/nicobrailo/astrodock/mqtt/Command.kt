package com.nicobrailo.astrodock.mqtt

import com.nicobrailo.astrodock.call.CallVerb
import com.nicobrailo.astrodock.immich.AlbumFilter

// The commands from the homeboard bridge's spec that mean something here.
//
// Its other commands (set_svg_overlay, set_render_config, set_embed_qr,
// set_target_size) belong to the homeboard's own renderer and are dropped.
// One of these is not from the spec: set_album_filter, which chooses the albums
// the slideshow takes pictures from (see AlbumFilter). The homeboard reads its
// pictures from disk, so it has nothing to say about Immich albums. The call
// ones aren't from the spec either: they are how two devices set up a call
// (see call/Calls.kt and CALLING.md). Nor is doorbell/ring, which zmw_homeboard
// sends when someone rings at the door (see doorbell/Doorbell.kt), nor the
// voice ones, its replies to what was said after the wake word (see
// StateReporter.sendUtterance and voice/Voice.kt).
sealed interface Command {
    object Next : Command
    object Previous : Command
    object ForceOn : Command
    object ForceOff : Command
    data class TransitionSeconds(val seconds: Int) : Command
    // timeoutSeconds 0 means it stays until something replaces it; an empty
    // message clears whatever is on screen. owner is for whoever needs to end
    // it later (see EndAnnouncement); plain announcements have none.
    data class Announce(val message: String, val timeoutSeconds: Int, val owner: Any? = null) : Command
    // Takes the announcement down afterSeconds from now, but only if it is
    // still the one owner put up: anything shown since has taken its place
    data class EndAnnouncement(val owner: Any, val afterSeconds: Int) : Command
    // An audio file to fetch and play. volumePercent is the media volume to
    // play it at, 0 to 100; message is the text shown while it plays, null
    // for none given.
    data class AnnounceAudio(val uri: String, val message: String?, val volumePercent: Int) : Command
    // The whole filter, so whatever the payload leaves out is cleared
    data class SetAlbumFilter(val filter: AlbumFilter) : Command
    // The MQTT broker changed the settings (config/ManagedConfig.kt), for the
    // slideshow on screen to read them again. Not from a topic of its own.
    object SettingsChanged : Command
    // A message from another device about a call. Every one has the call's
    // id; an offer also has who is calling (`from`, their prefix), when
    // (`sentAt`, seconds) and `sdp`, an answer has `sdp`, and a rejection
    // `reason`, as may a hangup. A ringing has nothing else.
    // Someone rang at the door. rtspUrl is the camera stream to show, with its
    // credentials, or null if the ring came without one we can play.
    class DoorbellRing(val rtspUrl: String?) : Command {
        // The URL carries the camera's password, which has no place in a log
        override fun toString() = "DoorbellRing(${if (rtspUrl == null) "no stream" else "with a stream"})"
    }
    // zmw_homeboard got request id and is having it transcribed
    data class VoiceProcessing(val id: Long) : Command
    // What zmw_speech_to_text understood of request id; empty for nothing
    data class VoiceTranscription(val id: Long, val text: String) : Command
    // What came of request id, to show
    data class VoiceResult(val id: Long, val message: String) : Command
    // Whether request id's trigger was the wake word, which the listener
    // waits for before it chimes, and what zmw_homeboard heard in it; or,
    // with error (its code, eg stt_timeout), that it couldn't check
    data class WakewordVerdict(val id: Long, val accept: Boolean, val heard: String?, val error: String?) : Command
    data class CallSignal(
        val verb: CallVerb,
        val callId: String,
        val from: String? = null,
        val sentAt: Long? = null,
        val sdp: String? = null,
        val reason: String? = null,
    ) : Command
}

// Which command a topic asks for. The payload is parsed separately, because
// parsing JSON needs Android's org.json.
enum class CommandKind {
    NEXT,
    PREVIOUS,
    FORCE_ON,
    FORCE_OFF,
    TRANSITION_SECONDS,
    ANNOUNCE,
    ANNOUNCE_AUDIO,
    ALBUM_FILTER,
    CALL_OFFER,
    CALL_ANSWER,
    CALL_REJECT,
    CALL_HANGUP,
    CALL_RINGING,
    DOORBELL_RING,
    VOICE_PROCESSING,
    VOICE_TRANSCRIPTION,
    VOICE_RESULT,
    VOICE_WAKEWORD,
}

object Commands {
    // Everything below the prefix; the broker filters, we recognise
    const val TOPIC_FILTER = "cmd/#"

    fun kind(topic: String, topicPrefix: String): CommandKind? {
        if (!topic.startsWith(topicPrefix)) return null
        return when (topic.removePrefix(topicPrefix)) {
            "cmd/ambience/next" -> CommandKind.NEXT
            "cmd/ambience/prev" -> CommandKind.PREVIOUS
            "cmd/presence/force_on" -> CommandKind.FORCE_ON
            "cmd/presence/force_off" -> CommandKind.FORCE_OFF
            "cmd/ambience/set_transition_time_secs" -> CommandKind.TRANSITION_SECONDS
            "cmd/ambience/announce" -> CommandKind.ANNOUNCE
            "cmd/ambience/announce_audio" -> CommandKind.ANNOUNCE_AUDIO
            "cmd/ambience/set_album_filter" -> CommandKind.ALBUM_FILTER
            "cmd/call/offer" -> CommandKind.CALL_OFFER
            "cmd/call/answer" -> CommandKind.CALL_ANSWER
            "cmd/call/reject" -> CommandKind.CALL_REJECT
            "cmd/call/hangup" -> CommandKind.CALL_HANGUP
            "cmd/call/ringing" -> CommandKind.CALL_RINGING
            "cmd/doorbell/ring" -> CommandKind.DOORBELL_RING
            "cmd/voice/processing" -> CommandKind.VOICE_PROCESSING
            "cmd/voice/transcription" -> CommandKind.VOICE_TRANSCRIPTION
            "cmd/voice/result" -> CommandKind.VOICE_RESULT
            "cmd/voice/wakeword" -> CommandKind.VOICE_WAKEWORD
            else -> null
        }
    }
}
