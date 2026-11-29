package io.legado.app.help.manga

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtLoggingLevel
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** No Android dependency, so the bundled model can also be tested on the host JVM. */
class SuperResolutionModel(model: ByteArray) : Closeable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = createSession(model)
    private val inputBuffer by lazy {
        ByteBuffer.allocateDirect(3 * SuperResolutionTiles.INPUT * SuperResolutionTiles.INPUT * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
    private val outputBuffer by lazy {
        ByteBuffer.allocateDirect(SuperResolutionTiles.OUTPUT * SuperResolutionTiles.OUTPUT * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
    private val inputTensorDelegate = lazy {
        OnnxTensor.createTensor(environment, inputBuffer,
            longArrayOf(1, 3, SuperResolutionTiles.INPUT.toLong(), SuperResolutionTiles.INPUT.toLong()))
    }
    private val outputTensorDelegate = lazy {
        OnnxTensor.createTensor(environment, outputBuffer,
            longArrayOf(1, 1, SuperResolutionTiles.OUTPUT.toLong(), SuperResolutionTiles.OUTPUT.toLong()))
    }

    private fun createSession(model: ByteArray) = OrtSession.SessionOptions().use { options ->
        options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        options.setCPUArenaAllocator(false)
        options.setMemoryPatternOptimization(false)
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
        session.run(inputs, outputs).use {
            outputBuffer.duplicate().apply { rewind() }.get(luminance)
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
