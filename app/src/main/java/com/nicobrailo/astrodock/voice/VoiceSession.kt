package com.nicobrailo.astrodock.voice

// What the overlay says from the wake word to the answer, as one request at a
// time goes through it:
// - CHECKING: the wake word was heard and what follows is being recorded,
//   while zmw_homeboard checks the phrase was really said: dark, no words,
//   no chime;
// - LISTENING: the wake word was heard and what follows is being recorded;
// - WAITING: the recording went to zmw_homeboard, and nothing came back yet;
// - TRANSCRIBING: zmw_homeboard has it, and handed it to zmw_speech_to_text,
//   which tells "it got there" from "nothing reached zmw_homeboard";
// - HEARD: what zmw_speech_to_text understood, while the result is awaited;
// - ANSWERED: the result;
// - FAILED: why there will be no answer.
// Each stage has a deadline, after which the overlay goes, or, for a request
// nobody answered, says so first. A reply is only taken for the request it
// names, so a slow one that arrives after the next wake word is dropped.
//
// Pure, so it is unit tested; times are SystemClock.elapsedRealtime().
class VoiceSession {
    enum class Phase { CHECKING, LISTENING, WAITING, TRANSCRIBING, HEARD, ANSWERED, FAILED }
    // UNAVAILABLE: zmw_homeboard couldn't check the wake word, or didn't
    // answer in time, with the reason as the text
    enum class Failure { NOT_SENT, NO_ANSWER, NOTHING_UNDERSTOOD, UNAVAILABLE }

    // text is what was understood for HEARD, the result for ANSWERED, and
    // the error code for an UNAVAILABLE failure; failure only for FAILED
    data class Shown(val phase: Phase, val text: String? = null, val failure: Failure? = null)

    // Null while the overlay is down
    var shown: Shown? = null
        private set

    // The request being answered, null before it is sent
    var id: Long? = null
        private set

    // When expire() next has something to do, null while the overlay is down
    var deadline: Long? = null
        private set

    fun checking(now: Long) = show(Shown(Phase.CHECKING), null, now + CHECKING_MILLIS)

    fun listening(now: Long) = show(Shown(Phase.LISTENING), null, now + LISTENING_MILLIS)

    // The listener stopped without a recording to send: nothing was said,
    // zmw_homeboard said the phrase wasn't, or the microphone closed; or,
    // with error, zmw_homeboard couldn't check it, which is shown
    fun stopped(error: String? = null, now: Long = 0) {
        if (shown?.phase != Phase.LISTENING && shown?.phase != Phase.CHECKING) return
        if (error == null) {
            hide()
        } else {
            show(Shown(Phase.FAILED, error, Failure.UNAVAILABLE), null, now + FAILED_MILLIS)
        }
    }

    fun sent(id: Long, now: Long) = show(Shown(Phase.WAITING), id, now + ANSWER_MILLIS)

    fun notSent(now: Long) = show(Shown(Phase.FAILED, failure = Failure.NOT_SENT), null, now + FAILED_MILLIS)

    // zmw_homeboard got the recording. Returns whether it was taken: for the
    // request on screen, before anything else came back. The wait for the
    // transcription starts again, since it only starts now.
    fun processing(id: Long, now: Long): Boolean {
        if (id != this.id || shown?.phase != Phase.WAITING) return false
        show(Shown(Phase.TRANSCRIBING), id, now + ANSWER_MILLIS)
        return true
    }

    // Returns whether it was taken: for the request on screen, and before its
    // result. An empty transcription means nothing was understood.
    fun transcription(id: Long, text: String, now: Long): Boolean {
        if (id != this.id || !awaitingTranscription()) return false
        val heard = text.trim()
        if (heard.isEmpty()) {
            show(Shown(Phase.FAILED, failure = Failure.NOTHING_UNDERSTOOD), id, now + FAILED_MILLIS)
        } else {
            // There may be no result to wait for, so it doesn't say nobody
            // answered when this runs out
            show(Shown(Phase.HEARD, heard), id, now + RESULT_MILLIS)
        }
        return true
    }

    // A result may come without the transcription before it
    fun result(id: Long, message: String, now: Long): Boolean {
        if (id != this.id || !(awaitingTranscription() || shown?.phase == Phase.HEARD)) return false
        val text = message.trim()
        if (text.isEmpty()) hide() else show(Shown(Phase.ANSWERED, text), id, now + ANSWERED_MILLIS)
        return true
    }

    // Returns whether anything changed
    fun expire(now: Long): Boolean {
        val due = deadline ?: return false
        if (now < due) return false
        if (awaitingTranscription()) {
            show(Shown(Phase.FAILED, failure = Failure.NO_ANSWER), id, now + FAILED_MILLIS)
        } else {
            hide()
        }
        return true
    }

    private fun awaitingTranscription(): Boolean =
        shown?.phase == Phase.WAITING || shown?.phase == Phase.TRANSCRIBING

    private fun show(shown: Shown, id: Long?, deadline: Long) {
        this.shown = shown
        this.id = id
        this.deadline = deadline
    }

    private fun hide() {
        shown = null
        id = null
        deadline = null
    }

    companion object {
        // The longest recording (8s) and then some, in case the listener
        // never says it is over, as when its process dies
        const val LISTENING_MILLIS = 12_000L
        // The listener gives up on the verdict after 4s; this is in case it
        // never says so
        const val CHECKING_MILLIS = 6_000L
        // For the transcription, or the result: Whisper on the house's CPU
        // takes a second or two for a few seconds of speech
        const val ANSWER_MILLIS = 15_000L
        const val RESULT_MILLIS = 10_000L
        const val ANSWERED_MILLIS = 6_000L
        const val FAILED_MILLIS = 4_000L
    }
}
