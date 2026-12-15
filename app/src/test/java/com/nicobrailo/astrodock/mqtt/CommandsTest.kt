package com.nicobrailo.astrodock.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandsTest {
    private val prefix = "portalgo/"

    @Test
    fun recognisesTheCommandsWeSupport() {
        assertEquals(CommandKind.NEXT, Commands.kind("${prefix}cmd/ambience/next", prefix))
        assertEquals(CommandKind.PREVIOUS, Commands.kind("${prefix}cmd/ambience/prev", prefix))
        assertEquals(CommandKind.FORCE_ON, Commands.kind("${prefix}cmd/presence/force_on", prefix))
        assertEquals(CommandKind.FORCE_OFF, Commands.kind("${prefix}cmd/presence/force_off", prefix))
        assertEquals(
            CommandKind.TRANSITION_SECONDS,
            Commands.kind("${prefix}cmd/ambience/set_transition_time_secs", prefix)
        )
        assertEquals(CommandKind.ANNOUNCE, Commands.kind("${prefix}cmd/ambience/announce", prefix))
        assertEquals(
            CommandKind.ANNOUNCE_AUDIO,
            Commands.kind("${prefix}cmd/ambience/announce_audio", prefix)
        )
        assertEquals(
            CommandKind.ALBUM_FILTER,
            Commands.kind("${prefix}cmd/ambience/set_album_filter", prefix)
        )
    }

    @Test
    fun recognisesTheCallMessages() {
        assertEquals(CommandKind.CALL_OFFER, Commands.kind("${prefix}cmd/call/offer", prefix))
        assertEquals(CommandKind.CALL_ANSWER, Commands.kind("${prefix}cmd/call/answer", prefix))
        assertEquals(CommandKind.CALL_REJECT, Commands.kind("${prefix}cmd/call/reject", prefix))
        assertEquals(CommandKind.CALL_HANGUP, Commands.kind("${prefix}cmd/call/hangup", prefix))
        assertEquals(CommandKind.CALL_RINGING, Commands.kind("${prefix}cmd/call/ringing", prefix))
        // Another device's call messages aren't ours to act on
        assertNull(Commands.kind("kitchen/cmd/call/offer", prefix))
    }

    @Test
    fun recognisesTheDoorbell() {
        assertEquals(CommandKind.DOORBELL_RING, Commands.kind("${prefix}cmd/doorbell/ring", prefix))
        assertNull(Commands.kind("kitchen/cmd/doorbell/ring", prefix))
    }

    @Test
    fun recognisesTheVoiceReplies() {
        assertEquals(CommandKind.VOICE_PROCESSING, Commands.kind("${prefix}cmd/voice/processing", prefix))
        assertEquals(CommandKind.VOICE_TRANSCRIPTION, Commands.kind("${prefix}cmd/voice/transcription", prefix))
        assertEquals(CommandKind.VOICE_RESULT, Commands.kind("${prefix}cmd/voice/result", prefix))
        assertEquals(CommandKind.VOICE_WAKEWORD, Commands.kind("${prefix}cmd/voice/wakeword", prefix))
        // What we send isn't a command
        assertNull(Commands.kind("${prefix}on_wakeword/recording", prefix))
    }

    @Test
    fun ignoresTheRest() {
        // The homeboard's own renderer commands
        assertNull(Commands.kind("${prefix}cmd/ambience/set_svg_overlay", prefix))
        assertNull(Commands.kind("${prefix}cmd/photo_provider/set_target_size", prefix))
        assertNull(Commands.kind("${prefix}cmd/nonsense", prefix))
        // Another device's topics, which we shouldn't act on
        assertNull(Commands.kind("homeboard_patio/cmd/ambience/next", prefix))
        // Our own state topics
        assertNull(Commands.kind("${prefix}state/occupancy", prefix))
    }
}
