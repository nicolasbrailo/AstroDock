package com.nicobrailo.astrodock.voice

import com.nicobrailo.astrodock.voice.VoiceSession.Companion.ANSWERED_MILLIS
import com.nicobrailo.astrodock.voice.VoiceSession.Companion.CHECKING_MILLIS
import com.nicobrailo.astrodock.voice.VoiceSession.Companion.ANSWER_MILLIS
import com.nicobrailo.astrodock.voice.VoiceSession.Companion.FAILED_MILLIS
import com.nicobrailo.astrodock.voice.VoiceSession.Companion.LISTENING_MILLIS
import com.nicobrailo.astrodock.voice.VoiceSession.Companion.RESULT_MILLIS
import com.nicobrailo.astrodock.voice.VoiceSession.Failure
import com.nicobrailo.astrodock.voice.VoiceSession.Phase
import com.nicobrailo.astrodock.voice.VoiceSession.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionTest {
    @Test
    fun goesFromListeningToTheAnswer() {
        val session = VoiceSession()
        session.listening(0)
        assertEquals(Shown(Phase.LISTENING), session.shown)
        session.sent(1L, 3_000)
        assertEquals(Shown(Phase.WAITING), session.shown)
        assertEquals(1L, session.id)
        assertTrue(session.transcription(1L, " turn on the lights ", 4_000))
        assertEquals(Shown(Phase.HEARD, "turn on the lights"), session.shown)
        assertTrue(session.result(1L, "Lights on", 5_000))
        assertEquals(Shown(Phase.ANSWERED, "Lights on"), session.shown)
        // And then goes
        assertFalse(session.expire(5_000 + ANSWERED_MILLIS - 1))
        assertTrue(session.expire(5_000 + ANSWERED_MILLIS))
        assertNull(session.shown)
        assertNull(session.deadline)
    }

    @Test
    fun saysItIsTranscribingOnceZmwHomeboardHasIt() {
        val session = VoiceSession()
        session.sent(1L, 0)
        assertTrue(session.processing(1L, 10_000))
        assertEquals(Shown(Phase.TRANSCRIBING), session.shown)
        // The wait starts again from there
        assertFalse(session.expire(ANSWER_MILLIS))
        assertTrue(session.transcription(1L, "lights on", 12_000))
        assertEquals(Shown(Phase.HEARD, "lights on"), session.shown)
        // And only once
        assertFalse(session.processing(1L, 13_000))
    }

    @Test
    fun saysNobodyAnsweredWhileTranscribing() {
        val session = VoiceSession()
        session.sent(1L, 0)
        session.processing(1L, 1_000)
        assertFalse(session.processing(2L, 1_000))
        assertTrue(session.expire(1_000 + ANSWER_MILLIS))
        assertEquals(Shown(Phase.FAILED, failure = Failure.NO_ANSWER), session.shown)
    }

    @Test
    fun staysDarkWhileTheWakeWordIsChecked() {
        val session = VoiceSession()
        session.checking(0)
        assertEquals(Shown(Phase.CHECKING), session.shown)
        // Confirmed: listening as usual
        session.listening(300)
        assertEquals(Shown(Phase.LISTENING), session.shown)
    }

    @Test
    fun goesAwayWhenTheWakeWordIsTurnedDown() {
        val session = VoiceSession()
        session.checking(0)
        session.stopped()
        assertNull(session.shown)
    }

    @Test
    fun saysWhenTheWakeWordCouldNotBeChecked() {
        val session = VoiceSession()
        session.checking(0)
        session.stopped("stt_timeout", 3_000)
        assertEquals(Shown(Phase.FAILED, "stt_timeout", Failure.UNAVAILABLE), session.shown)
        assertTrue(session.expire(3_000 + FAILED_MILLIS))
        assertNull(session.shown)
    }

    @Test
    fun anErrorOnlyEndsListening() {
        // A late one doesn't replace a request already on its way
        val session = VoiceSession()
        session.sent(1L, 0)
        session.stopped("no_answer", 1_000)
        assertEquals(Shown(Phase.WAITING), session.shown)
    }

    @Test
    fun givesUpCheckingIfTheListenerNeverSaysItIsOver() {
        val session = VoiceSession()
        session.checking(0)
        assertFalse(session.expire(CHECKING_MILLIS - 1))
        assertTrue(session.expire(CHECKING_MILLIS))
        assertNull(session.shown)
    }

    @Test
    fun saysNobodyAnswered() {
        val session = VoiceSession()
        session.sent(1L, 0)
        assertTrue(session.expire(ANSWER_MILLIS))
        assertEquals(Shown(Phase.FAILED, failure = Failure.NO_ANSWER), session.shown)
        assertTrue(session.expire(ANSWER_MILLIS + FAILED_MILLIS))
        assertNull(session.shown)
    }

    @Test
    fun goesQuietlyWhenNoResultFollowsTheTranscription() {
        val session = VoiceSession()
        session.sent(1L, 0)
        session.transcription(1L, "hello", 1_000)
        assertTrue(session.expire(1_000 + RESULT_MILLIS))
        assertNull(session.shown)
    }

    @Test
    fun dropsRepliesToAnotherRequest() {
        val session = VoiceSession()
        session.sent(1L, 0)
        session.listening(1_000)
        session.sent(2L, 2_000)
        assertFalse(session.transcription(1L, "too late", 3_000))
        assertFalse(session.result(1L, "too late", 3_000))
        assertEquals(Shown(Phase.WAITING), session.shown)
        // Nor a second transcription, once there was one
        assertTrue(session.transcription(2L, "first", 3_000))
        assertFalse(session.transcription(2L, "second", 3_500))
        assertEquals(Shown(Phase.HEARD, "first"), session.shown)
    }

    @Test
    fun takesAResultWithoutATranscription() {
        val session = VoiceSession()
        session.sent(1L, 0)
        assertTrue(session.result(1L, "Done", 1_000))
        assertEquals(Shown(Phase.ANSWERED, "Done"), session.shown)
    }

    @Test
    fun saysWhenNothingWasUnderstood() {
        val session = VoiceSession()
        session.sent(1L, 0)
        assertTrue(session.transcription(1L, "  ", 1_000))
        assertEquals(Shown(Phase.FAILED, failure = Failure.NOTHING_UNDERSTOOD), session.shown)
    }

    @Test
    fun stopsListeningWithNothingToSend() {
        val session = VoiceSession()
        session.listening(0)
        session.stopped()
        assertNull(session.shown)
        // Only listening is stopped, not a request waiting for its answer
        session.sent(1L, 0)
        session.stopped()
        assertEquals(Shown(Phase.WAITING), session.shown)
    }

    @Test
    fun givesUpListeningIfTheListenerNeverSaysItIsOver() {
        val session = VoiceSession()
        session.listening(0)
        assertTrue(session.expire(LISTENING_MILLIS))
        assertNull(session.shown)
    }

    @Test
    fun saysWhenItCouldNotSend() {
        val session = VoiceSession()
        session.listening(0)
        session.notSent(1_000)
        assertEquals(Shown(Phase.FAILED, failure = Failure.NOT_SENT), session.shown)
        assertTrue(session.expire(1_000 + FAILED_MILLIS))
        assertNull(session.shown)
    }
}
