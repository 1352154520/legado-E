package io.legado.app.help.manga

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.providers.NNAPIFlags
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumSet

/** No Android dependency, so the bundled model can also be tested on the host JVM. */
class SuperResolutionModel(private val model: ByteArray, preferNnapi: Boolean = false) : Closeable {
    private val environment = OrtEnvironment.getEnvironment()
    private var usingNnapi = preferNnapi
    private var session = try {
        createSession(usingNnapi)
    } catch (error: OrtException) {
        if (!usingNnapi) throw error
        usingNnapi = false
        createSession(false)
    }
    private val inputBuffer by lazy {
        ByteBuffer.allocateDirect(3 * SuperResolutionTiles.INPUT * SuperResolutionTiles.INPUT * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
    private val outputBuffer by lazy {
        ByteBuffer.allocateDirect(3 * SuperResolutionTiles.OUTPUT * SuperResolutionTiles.OUTPUT * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
    private val inputTensorDelegate = lazy {
        OnnxTensor.createTensor(environment, inputBuffer,
            longArrayOf(1, 3, SuperResolutionTiles.INPUT.toLong(), SuperResolutionTiles.INPUT.toLong()))
    }
    private val outputTensorDelegate = lazy {
        OnnxTensor.createTensor(environment, outputBuffer,
            longArrayOf(1, 3, SuperResolutionTiles.OUTPUT.toLong(), SuperResolutionTiles.OUTPUT.toLong()))
    }

    private fun createSession(useNnapi: Boolean) = OrtSession.SessionOptions().use { options ->
        options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        options.setCPUArenaAllocator(false)
        options.setMemoryPatternOptimization(false)
        if (useNnapi) options.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
        environment.createSession(model, options)
    }

    @Synchronized
    fun predict(
        input: FloatArray,
        luminance: FloatArray = FloatArray(SuperResolutionTiles.OUTPUT * SuperResolutionTiles.OUTPUT),
    ): FloatArray {
        require(input.size == 3 * SuperResolutionTiles.INPUT * SuperResolutionTiles.INPUT)
        inputBuffer.clear()
        inputBuffer.put(input)
        inputBuffer.rewind()
        val inputs = mapOf(session.inputNames.single() to inputTensorDelegate.value)
        val outputs = mapOf(session.outputNames.single() to outputTensorDelegate.value)
        val result = try {
            session.run(inputs, outputs)
        } catch (error: OrtException) {
            if (!usingNnapi) throw error
            val cpuSession = createSession(false)
            val failedSession = session
            session = cpuSession
            usingNnapi = false
            failedSession.close()
            session.run(inputs, outputs)
        }
        result.use {
            val buffer = outputBuffer
            val plane = SuperResolutionTiles.OUTPUT * SuperResolutionTiles.OUTPUT
            for (index in 0 until plane) {
                luminance[index] = 0.299f * buffer[index] + 0.587f * buffer[plane + index] +
                    0.114f * buffer[2 * plane + index]
            }
            return luminance
        }
    }

    @Synchronized
    override fun close() {
        try {
            if (inputTensorDelegate.isInitialized()) inputTensorDelegate.value.close()
            if (outputTensorDelegate.isInitialized()) outputTensorDelegate.value.close()
        } finally {
            session.close()
        }
    }
}
