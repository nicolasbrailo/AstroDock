package com.nicobrailo.astrodock.wakeword

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException

// Listens for the wake word whenever ListenGate allows, and chimes when it
// hears it. With the verify setting on, it doesn't chime yet: the pretrained
// models fire on TV and conversation, so the 2s that made it fire go to
// zmw_homeboard (through AstroDock, with the on_wakeword/triggered event),
// which transcribes them and says whether the phrase was really said
// (ACTION_VERDICT). Meanwhile AstroDock darkens the screen and the recording
// carries on, so a command said in the same breath isn't lost; the chime
// plays once zmw_homeboard says yes, and the recording is dropped if it says
// no, says it couldn't check (an error, which AstroDock shows), or says
// nothing within VERDICT_MILLIS (shown as the error no_answer). It runs while the wake word is enabled or its settings screen is
// open, whether or not the microphone is, since that is what receives
// AstroDock's state broadcasts (a receiver in the manifest wouldn't get
// them), and in the foreground, because up to Android 9 an app in the
// background records silence. That isn't enough on a Portal, which silences
// any app without an activity in front (see the platform notes in
// AGENTS.md), which is why this is a process of AstroDock's rather than an app
// of its own: the home screen being in front is what lets it hear.
//
// Everything here runs on the main thread (the broadcasts arrive on it, and
// MicReader reports on it), but for the samples, which are scored on the
// microphone's thread.
class ListenerService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var chime: Chime
    private var state: AstroDockState? = null
    private var models: WakeWordModels? = null
    // Null if it can't be loaded, which leaves the level alone to say what
    // is speech: worse, but still a wake word
    private var vad: SileroVad? = null
    private var modelProblem: String? = null
    private var mic: MicReader? = null
    // Read on the microphone's thread; set from the settings on every update
    @Volatile
    private var threshold = WakewordSettings.DEFAULT_THRESHOLD / 100f
    @Volatile
    private var verify = true
    // The source the open microphone records from, to notice it changing
    private var micSource: Int? = null
    // After the microphone failed: when to try again, and why it failed
    private var retryAt = 0L
    private var micProblem: String? = null
    private var shownText: String? = null
    private val retry = Runnable { update() }
    private var levelLoggedAt = 0L
    // Between hearing the wake word and the end of what is said after it,
    // while AstroDock shows that it is listening: the id that AstroDock's
    // events about it, and the replies to them, carry. Null otherwise.
    private var recordingId: Long? = null
    // Its trigger, the 2s that made the detector fire, saved as it fired
    private var triggerFile: File? = null
    // The recording waiting for zmw_homeboard's verdict, and, if it ended
    // first, what it recorded
    private var awaitingVerdict: Long? = null
    private var endedBeforeVerdict: Pair<Utterance, File?>? = null
    private val verdictTimeout = Runnable {
        awaitingVerdict?.let { verdict(it, accept = false, heard = null, error = NO_ANSWER) }
    }
    // For the microphone's thread: the recording whose chime has started,
    // and the one to drop
    @Volatile
    private var chimedId = 0L
    @Volatile
    private var droppedId = 0L

    private val verdictReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AstroDockState.ACTION_VERDICT) return
            verdict(
                intent.getLongExtra(AstroDockState.EXTRA_ID, 0),
                intent.getBooleanExtra(AstroDockState.EXTRA_ACCEPT, false),
                intent.getStringExtra(AstroDockState.EXTRA_HEARD),
                intent.getStringExtra(AstroDockState.EXTRA_ERROR),
            )
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AstroDockState.ACTION_STATE) return
            state = AstroDockState.parse(intent.getStringExtra(AstroDockState.EXTRA_STATE))
            update()
        }
    }

    private val micListener = object : MicReader.Listener {
        override fun onLevel(dbfs: Double) {
            ListenerStatus.level(dbfs)
            // Now and then, which is enough to tell a working microphone from
            // one that only gives silence
            val now = SystemClock.elapsedRealtime()
            if (now - levelLoggedAt >= LEVEL_LOG_MILLIS) {
                levelLoggedAt = now
                Log.d(TAG, "Level %.0f dBFS".format(dbfs))
            }
        }

        override fun onError(e: Exception) = micFailed(e)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_MIN)
        )
        val text = getString(R.string.status_starting)
        // The microphone type only exists from Android 11, and is only
        // required from 14
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, notification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification(text))
        }
        shownText = text
        chime = Chime()

        // Only AstroDock, which holds the permission, can send it
        ContextCompat.registerReceiver(
            this, stateReceiver, IntentFilter(AstroDockState.ACTION_STATE),
            AstroDockState.PERMISSION, null, ContextCompat.RECEIVER_EXPORTED,
        )
        // From AstroDock's main process, which is this app too
        ContextCompat.registerReceiver(
            this, verdictReceiver, IntentFilter(AstroDockState.ACTION_VERDICT),
            AstroDockState.PERMISSION, null, ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // Broadcasts only come on a change, so the current state is asked for
        sendBroadcast(
            Intent(AstroDockState.ACTION_REQUEST_STATE).setPackage(AstroDockState.ASTRODOCK_PACKAGE),
            AstroDockState.PERMISSION,
        )

        // A few MB, read in well under a second
        try {
            models = WakeWordModels(this)
            Log.i(TAG, "Models loaded")
        } catch (e: Exception) {
            // IOException for a missing asset, IllegalArgumentException for
            // one TensorFlow Lite can't read
            Log.e(TAG, "Can't load the models", e)
            modelProblem = getString(R.string.problem_model, e.message)
        }
        try {
            vad = SileroVad(this)
            Log.i(TAG, "Voice activity detector loaded")
        } catch (e: Exception) {
            // IOException for a missing asset, OrtException for one ONNX
            // Runtime can't read, UnsatisfiedLinkError isn't caught: without
            // its native code, nothing here would work either
            Log.e(TAG, "Can't load the voice activity detector, going by the level alone", e)
        }
        update()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        update()
        // Started again by the system if it is killed, so it outlives that
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(retry)
        unregisterReceiver(stateReceiver)
        unregisterReceiver(verdictReceiver)
        closeMic()
        models?.close()
        models = null
        vad?.close()
        vad = null
        chime.release()
        ListenerStatus.set(listening = false, refusal = Refusal.DISABLED, problem = null)
        super.onDestroy()
    }

    // Opens or closes the microphone as the gate says. Called on every
    // change that could make a difference.
    private fun update() {
        val enabled = WakewordSettings.enabled(this)
        val onScreen = ListenerStatus.onScreen
        if (!enabled && !onScreen) {
            stopSelf()
            return
        }
        val refusal = ListenGate.refusal(enabled, WakewordSettings.micGranted(this), state, onScreen)
        val source = WakewordSettings.source(this)
        threshold = WakewordSettings.threshold(this) / 100f
        verify = WakewordSettings.verify(this)
        // A new source needs a new recording
        if (micSource != null && micSource != source) closeMic()
        val now = SystemClock.elapsedRealtime()
        when {
            refusal != null -> closeMic()
            models == null -> closeMic()
            now < retryAt -> closeMic()
            else -> openMic(source)
        }
        val listening = mic != null
        val problem = modelProblem ?: micProblem.takeIf { refusal == null }
        ListenerStatus.set(listening, refusal, problem)
        showStatus(
            when {
                listening -> getString(R.string.status_listening)
                problem != null -> problem
                refusal != null -> getString(R.string.status_not_listening, getString(refusalText(refusal)))
                else -> getString(R.string.status_loading)
            }
        )
    }

    private fun openMic(source: Int) {
        if (mic != null) return
        val models = models ?: return
        try {
            val pipeline = Pipeline(models, vad)
            val newMic = MicReader(WakeWordDetector.SAMPLE_RATE, source, micListener, pipeline::accept)
            mic = newMic
            micSource = source
            newMic.start()
            micProblem = null
            Log.i(TAG, "Listening on source $source")
        } catch (e: IOException) {
            micFailed(e)
        }
    }

    private fun closeMic() {
        val wasOpen = mic != null
        mic?.stop()
        mic = null
        micSource = null
        // A recording cut short: AstroDock is told it's over
        if (recordingId != null) recorded(null)
        if (wasOpen) {
            ListenerStatus.level(null)
            Log.i(TAG, "Stopped listening")
        }
    }

    // What the microphone's samples go through, on its thread: the detector
    // until the wake word is heard, then what is said after it, then the
    // detector again. Afresh with each opening of the microphone, so a phrase
    // can't be made of sound from before it last closed.
    private inner class Pipeline(private val models: WakeWordModels, vad: SileroVad?) {
        // One stream for the detector and the recording, which take turns
        // feeding it, since it follows the sound from one frame to the next
        private val speech = vad?.let { SpeechStream(it) }
        private var detector = WakeWordDetector(models, speech = speech)
        private var trigger = WakeWordTrigger()
        private var utterance: Utterance? = null
        // The id of the recording under way, and whether its chime has started
        private var utteranceId = 0L
        private var chimed = false
        // What the detector heard last, to send what made it fire
        private val recent = RecentAudio(TRIGGER_SAMPLES)
        private var reportedAt = SystemClock.elapsedRealtime()
        private var wasSkipping = false

        fun accept(samples: ShortArray, count: Int) {
            val current = utterance
            if (current != null) {
                if (droppedId == utteranceId) {
                    // zmw_homeboard said the phrase wasn't said
                    utterance = null
                    restart()
                    return
                }
                if (!chimed && chimedId == utteranceId) {
                    current.chimeStarted()
                    chimed = true
                }
                if (current.accept(samples, count)) finish(current)
                return
            }
            // The whole read, though the phrase may end before its end: what
            // follows it in the read is lost to the recording (see below), so
            // this way the two are one stretch of sound
            recent.add(samples, count)
            val processed = detector.chunksProcessed
            val scores = detector.accept(samples, count)
            for (score in scores) {
                val id = onScore(score) ?: continue
                val verifying = verify
                utterance = Utterance(detector.noiseFloor ?: DEFAULT_FLOOR_DB, speech, chimeAtStart = !verifying)
                utteranceId = id
                chimed = !verifying
                val trigger = saveTrigger(id, recent.snapshot())
                recent.clear()
                main.post { heard(id, score, verifying, trigger) }
                // The rest of this read is lost, a tenth of a second at most
                return
            }
            // Nothing run through the models: the room is quiet
            val skipping = scores.isEmpty() && detector.chunksProcessed == processed
            if (skipping != wasSkipping) {
                wasSkipping = skipping
                main.post { ListenerStatus.skipping(skipping) }
            }
            val now = SystemClock.elapsedRealtime()
            if (now - reportedAt >= SKIP_LOG_MILLIS) {
                reportedAt = now
                Log.d(TAG, "Ran the models on %d of %d chunks so far, the speech detector on %d, %d of them speech".format(
                    detector.chunksProcessed, detector.chunksIn, detector.chunksHeard, detector.chunksSpeech))
            }
        }

        // The new recording's id if this score is the wake word, else null
        private fun onScore(score: Float): Long? {
            val heard = trigger.offer(score, threshold)
            val id = if (heard) WakewordSettings.nextRecordingId(this@ListenerService) else null
            // The near misses too, which is what tuning the threshold goes by
            if (score >= LOG_SCORE) Log.d(TAG, "Score %.2f".format(score))
            main.post { ListenerStatus.score(score) }
            return id
        }

        // The windows hold sound from before the recording
        private fun restart() {
            detector = WakeWordDetector(models, speech = speech)
            trigger = WakeWordTrigger()
        }

        private fun finish(done: Utterance) {
            utterance = null
            restart()
            val wav = Utterance.wav(done.pcm(), WakeWordDetector.SAMPLE_RATE)
            try {
                File(filesDir, LAST_RECORDING).writeBytes(wav)
            } catch (e: IOException) {
                Log.w(TAG, "Can't save the recording", e)
            }
            Log.i(TAG, "Recorded %d ms, ended by %s".format(done.durationMillis, done.end))
            // Nothing said is nothing to send
            val id = utteranceId
            // Nothing said is nothing to send
            val file = if (done.end == Utterance.End.NOTHING_SAID) null else save(id, "$id.wav", wav)
            main.post { recorded(done, id, file) }
        }

        // The 2s before the phrase was heard, for AstroDock to send on
        private fun saveTrigger(id: Long, samples: ShortArray): File? =
            save(id, "$id.trigger.wav", Utterance.wav(Utterance.pcm(samples), WakeWordDetector.SAMPLE_RATE))
    }

    // A file for AstroDock to send and then delete. Null if it can't be
    // written. On the microphone's thread.
    private fun save(id: Long, name: String, wav: ByteArray): File? {
        val file = File(File(filesDir, AstroDockState.UTTERANCES_DIR), name)
        return try {
            file.parentFile?.mkdirs()
            file.writeBytes(wav)
            file
        } catch (e: IOException) {
            Log.w(TAG, "Can't save $name of recording $id", e)
            file.delete()
            null
        }
    }

    // The wake word was heard and recording id started, with trigger the
    // sound that made the detector fire
    private fun heard(id: Long, score: Float, verifying: Boolean, trigger: File?) {
        Log.i(TAG, "Heard the wake word, score %.2f, recording $id%s".format(score, if (verifying) ", waiting for the verdict" else ""))
        ListenerStatus.heard(score)
        recordingId = id
        triggerFile = trigger
        if (verifying) {
            awaitingVerdict = id
            main.removeCallbacks(verdictTimeout)
            main.postDelayed(verdictTimeout, VERDICT_MILLIS)
        } else {
            chime.play()
        }
        sendListening(true, id, verifying, trigger, score)
    }

    // zmw_homeboard's verdict on recording id's trigger. An error, which
    // NO_ANSWER is for none in time, means it couldn't check, whatever accept
    // says.
    private fun verdict(id: Long, accept: Boolean, heard: String?, error: String? = null) {
        if (id != awaitingVerdict) {
            Log.i(TAG, "Dropping a verdict on recording $id: not the one waiting for it")
            return
        }
        awaitingVerdict = null
        main.removeCallbacks(verdictTimeout)
        val ended = endedBeforeVerdict
        endedBeforeVerdict = null
        if (accept && error == null) {
            Log.i(TAG, "zmw_homeboard heard the wake word in recording $id: '$heard'")
            ListenerStatus.verdict(true, heard, null)
            chime.play()
            chimedId = id
            sendListening(true, id)
            if (ended != null) recorded(ended.first, id, ended.second)
            return
        }
        when {
            error == NO_ANSWER -> Log.i(TAG, "No verdict on recording $id in ${VERDICT_MILLIS}ms, dropping it")
            error != null -> Log.w(TAG, "zmw_homeboard couldn't check recording $id ($error), dropping it")
            else -> Log.i(TAG, "zmw_homeboard didn't hear the wake word in recording $id ('$heard'), dropping it")
        }
        ListenerStatus.verdict(false, heard, error)
        droppedId = id
        ended?.second?.delete()
        recordingId = null
        triggerFile?.delete()
        triggerFile = null
        sendListening(false, id, error = error)
    }

    // A recording ended, null if cut short by the microphone closing; file
    // is what to send, if there is anything
    private fun recorded(done: Utterance?, id: Long? = recordingId, file: File? = null) {
        // Not the one AstroDock was told of: the microphone closed first, or
        // zmw_homeboard said no
        if (id == null || id != recordingId) {
            file?.delete()
            return
        }
        if (done != null && awaitingVerdict == id) {
            // Sent, or not, once the verdict comes
            endedBeforeVerdict = done to file
            return
        }
        if (awaitingVerdict == id) {
            awaitingVerdict = null
            main.removeCallbacks(verdictTimeout)
            endedBeforeVerdict?.second?.delete()
            endedBeforeVerdict = null
        }
        recordingId = null
        val trigger = triggerFile
        triggerFile = null
        if (done != null && file != null) {
            sendUtterance(id, file, trigger, done)
        } else {
            trigger?.delete()
            sendListening(false, id)
        }
        if (done != null) ListenerStatus.recorded(done.durationMillis, done.end!!.name.lowercase())
    }

    // Hands the recording to AstroDock, which sends it on and shows that it
    // is waiting for the answer, and deletes the files
    private fun sendUtterance(id: Long, file: File, trigger: File?, done: Utterance) {
        Log.i(TAG, "Handing over recording $id")
        sendBroadcast(
            Intent(AstroDockState.ACTION_UTTERANCE)
                .setPackage(AstroDockState.ASTRODOCK_PACKAGE)
                .putExtra(AstroDockState.EXTRA_ID, id)
                .putExtra(AstroDockState.EXTRA_PATH, file.absolutePath)
                .putExtra(AstroDockState.EXTRA_TRIGGER_PATH, trigger?.absolutePath)
                .putExtra(AstroDockState.EXTRA_DURATION_MILLIS, done.durationMillis)
                .putExtra(AstroDockState.EXTRA_END, done.end!!.name.lowercase()),
            AstroDockState.PERMISSION,
        )
    }

    // Tells AstroDock's slideshow to show, or stop showing, that it is
    // listening. The first of a recording also has its trigger and score,
    // which AstroDock sends to zmw_homeboard, and verifying true while
    // waiting for its verdict. One that stops it may have the error that did.
    private fun sendListening(
        listening: Boolean,
        id: Long,
        verifying: Boolean = false,
        trigger: File? = null,
        score: Float? = null,
        error: String? = null,
    ) {
        val intent = Intent(AstroDockState.ACTION_LISTENING)
            .setPackage(AstroDockState.ASTRODOCK_PACKAGE)
            .putExtra(AstroDockState.EXTRA_LISTENING, listening)
            .putExtra(AstroDockState.EXTRA_ID, id)
            .putExtra(AstroDockState.EXTRA_VERIFYING, verifying)
        trigger?.let { intent.putExtra(AstroDockState.EXTRA_TRIGGER_PATH, it.absolutePath) }
        score?.let { intent.putExtra(AstroDockState.EXTRA_SCORE, it) }
        error?.let { intent.putExtra(AstroDockState.EXTRA_ERROR, it) }
        sendBroadcast(intent, AstroDockState.PERMISSION)
    }

    // Usually another app holding the microphone, which up to Android 9 makes
    // ours fail to start. Tried again after a while, if the gate still allows.
    private fun micFailed(e: Exception) {
        Log.w(TAG, "Microphone failed", e)
        closeMic()
        micProblem = getString(R.string.problem_microphone, e.message)
        retryAt = SystemClock.elapsedRealtime() + RETRY_MILLIS
        main.removeCallbacks(retry)
        main.postDelayed(retry, RETRY_MILLIS)
        update()
    }

    private fun showStatus(text: String) {
        if (text == shownText) return
        shownText = text
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, WakewordActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_wakeword_mic)
            .setContentTitle(getString(R.string.wakeword_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    companion object {
        private const val TAG = "WakewordListener"
        private const val CHANNEL = "listener"
        private const val NOTIFICATION_ID = 1
        private const val RETRY_MILLIS = 10_000L
        private const val LEVEL_LOG_MILLIS = 3_000L
        private const val SKIP_LOG_MILLIS = 30_000L
        // What is sent of the sound before the wake word was heard: 2s, as
        // far back as its score looks (WakeWordDetector.BACKLOG_CHUNKS)
        private const val TRIGGER_SAMPLES = 2 * WakeWordDetector.SAMPLE_RATE
        // How long to wait for zmw_homeboard's verdict: about 0.3s is usual
        // (Canary on the 2s, measured 2026-12-02), but zmw_homeboard gives
        // zmw_speech_to_text 3s before it answers with stt_timeout, which
        // should get here to be shown, and the Portal's Wi-Fi now and then
        // adds 0.2s each way
        private const val VERDICT_MILLIS = 4_000L
        // The error for no verdict in time
        private const val NO_ANSWER = "no_answer"
        // For a recording that starts before the floor is known
        private const val DEFAULT_FLOOR_DB = -70.0
        // In filesDir, played back by the Wake Word screen
        const val LAST_RECORDING = "last_recording.wav"
        // Scores below this aren't worth a line in the log
        private const val LOG_SCORE = 0.1f

        fun intent(context: Context) = Intent(context, ListenerService::class.java)

        fun refusalText(refusal: Refusal): Int = when (refusal) {
            Refusal.DISABLED -> R.string.refusal_disabled
            Refusal.NO_MICROPHONE_PERMISSION -> R.string.refusal_no_microphone
            Refusal.NO_STATE -> R.string.refusal_no_state
            Refusal.CALL -> R.string.refusal_call
            Refusal.NIGHT -> R.string.refusal_night
            Refusal.NOT_ON_SCREEN -> R.string.refusal_not_on_screen
            Refusal.BLIND -> R.string.refusal_blind
            Refusal.NOBODY -> R.string.refusal_nobody
        }
    }
}
