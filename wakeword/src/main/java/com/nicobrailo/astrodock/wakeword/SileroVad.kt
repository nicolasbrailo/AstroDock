package com.nicobrailo.astrodock.wakeword

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

// Silero VAD (https://github.com/snakers4/silero-vad), run with ONNX Runtime,
// since it only comes as ONNX. build.gradle.kts downloads it into the assets.
// Its inputs are the frame with its context, its recurrent state, which is
// fed back from one frame to the next, and the sample rate; it returns the
// probability of speech and the new state. A frame (32ms) takes about 5ms on
// a Portal+ (measured 2026-11-29; neither full graph optimization, nor
// making the tensors once, nor XNNPACK changed that), so about 15% of a
// core while it runs, which is why the wake word detector only runs it on
// sound (see WakeWordDetector).
class SileroVad(context: Context) : SpeechStream.Model, Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    // The inputs, made once over direct buffers, which ONNX Runtime reads in
    // place, so a frame only writes into them
    private val frame = floats(SpeechStream.CONTEXT + SpeechStream.FRAME)
    private val state = floats(STATE_SIZE)
    private val frameTensor = OnnxTensor.createTensor(env, frame, longArrayOf(1, frame.capacity().toLong()))
    private val stateTensor = OnnxTensor.createTensor(env, state, STATE_SHAPE)
    private val sampleRate = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(WakeWordDetector.SAMPLE_RATE.toLong())), longArrayOf())
    private val inputs = mapOf("input" to frameTensor, "state" to stateTensor, "sr" to sampleRate)

    // How long a frame takes, logged now and then
    private var spent = 0L
    private var timed = 0

    init {
        val bytes = context.assets.open("${WakeWordModels.ASSETS}/$MODEL").use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(bytes, options)
    }

    override fun probability(input: FloatArray): Float {
        val start = SystemClock.elapsedRealtimeNanos()
        frame.clear()
        frame.put(input)
        val probability = session.run(inputs).use { result ->
            val output = (result.get(0) as OnnxTensor).floatBuffer.get(0)
            state.clear()
            state.put((result.get(1) as OnnxTensor).floatBuffer)
            output
        }
        spent += SystemClock.elapsedRealtimeNanos() - start
        if (++timed == TIMING_FRAMES) {
            Log.d(TAG, "Per frame: %.2f ms".format(spent / 1e6 / timed))
            spent = 0
            timed = 0
        }
        return probability
    }

    override fun reset() {
        state.clear()
        while (state.hasRemaining()) state.put(0f)
    }

    override fun close() {
        frameTensor.close()
        stateTensor.close()
        sampleRate.close()
        session.close()
    }

    companion object {
        private const val TAG = "SileroVad"
        private const val MODEL = "silero_vad.onnx"
        // [2, batch, 128]
        private val STATE_SHAPE = longArrayOf(2, 1, 128)
        private const val STATE_SIZE = 2 * 128
        // 10 seconds
        private const val TIMING_FRAMES = 312

        private fun floats(count: Int): FloatBuffer =
            ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
