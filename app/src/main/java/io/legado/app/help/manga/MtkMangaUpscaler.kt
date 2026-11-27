package io.legado.app.help.manga

import android.graphics.Bitmap
import android.os.Build
import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import io.legado.app.utils.CompletedFile
import splitties.init.appCtx
import java.io.Closeable
import java.io.File
import kotlin.math.roundToInt

/** The on-device validated v900 hybrid graph uses 256px NHWC tiles with 20px overlap per edge. */
internal object MtkMangaUpscaler {
    const val cacheVersion = "mtk-cugan-hybrid-db141a86"
    val supported get() = Build.DEVICE == "yili" && android.os.Process.is64Bit()

    private const val size = 256
    private const val border = 20
    private const val core = size - 2 * border

    fun render(source: Bitmap, output: Bitmap, checkActive: () -> Unit) {
        val modelFile = File(appCtx.cacheDir, "$cacheVersion.tflite")
        if (!modelFile.isFile) CompletedFile.write(modelFile) { out ->
            appCtx.assets.open("super_resolution/mtk-cugan-x2.tflite").use { it.copyTo(out) }
        }
        Session().use { session ->
            session.initialize(modelFile)
            val pixels = IntArray(size * size)
            val input = FloatArray(pixels.size * 3)
            val rgb = FloatArray(512 * 512 * 3)
            val tile = IntArray(core * core * 4)
            for (y in 0 until source.height step core) for (x in 0 until source.width step core) {
                checkActive()
                val left = maxOf(0, x - border)
                val top = maxOf(0, y - border)
                val right = minOf(source.width, x + size - border)
                val bottom = minOf(source.height, y + size - border)
                source.getPixels(pixels, 0, size, left, top, right - left, bottom - top)
                for (v in 0 until size) for (u in 0 until size) {
                    val srcY = (y + v - border).coerceIn(top, bottom - 1) - top
                    val srcX = (x + u - border).coerceIn(left, right - 1) - left
                    val color = pixels[srcY * size + srcX]
                    val i = (v * size + u) * 3
                    input[i] = (color ushr 16 and 255) / 255f
                    input[i + 1] = (color ushr 8 and 255) / 255f
                    input[i + 2] = (color and 255) / 255f
                }
                session.predict(input, rgb)
                checkActive()
                val width = 2 * minOf(core, source.width - x)
                val height = 2 * minOf(core, source.height - y)
                for (v in 0 until height) for (u in 0 until width) {
                    val i = ((v + 2 * border) * 512 + u + 2 * border) * 3
                    val alpha = pixels[(y + v / 2 - top) * size + x + u / 2 - left] and -0x1000000
                    tile[v * width + u] = alpha or (channel(rgb[i]) shl 16) or
                        (channel(rgb[i + 1]) shl 8) or channel(rgb[i + 2])
                }
                output.setPixels(tile, 0, width, x * 2, y * 2, width, height)
            }
        }
    }

    private fun channel(value: Float) = (value * 255).roundToInt().coerceIn(0, 255)

    private class Session : Closeable {
        private val directory = appCtx.applicationInfo.nativeLibraryDir
        private val lib = NativeLibrary.getInstance("$directory/libLiteRt.so")
        private val owned = ArrayDeque<Pair<String, Pointer>>()
        private val buffers = Array(2) { Memory(8) }
        private lateinit var compiled: Pointer
        private fun call(name: String, vararg args: Any) {
            val status = lib.getFunction("LiteRt$name").invokeInt(args)
            check(status == 0) { "LiteRT: $name ($status)" }
        }
        private fun handle(name: String, vararg args: Any): Pointer = Memory(8).use { out ->
            call(name, *args, out)
            out.getPointer(0)
        }
        private fun own(name: String, ptr: Pointer): Pointer {
            owned.addFirst(name to ptr)
            return ptr
        }
        fun initialize(file: File) {
            val env = Memory(48).use { options ->
                val bytes = directory.toByteArray()
                Memory(bytes.size + 1L).use { path ->
                    path.clear()
                    path.write(0, bytes, 0, bytes.size)
                    options.clear()
                    // LiteRtEnvOption entries: compiler and dispatch library directories.
                    for (index in 0..1) {
                        val offset = 24L * index
                        options.setInt(offset, index)
                        options.setInt(offset + 8, 8)
                        options.setPointer(offset + 16, path)
                    }
                    own("Environment", handle("CreateEnvironment", 2, options))
                }
            }
            val model = own("Model", handle("CreateModelFromFile", env, file.path))
            val opts = own("Options", handle("CreateOptions"))
            call("SetOptionsHardwareAccelerators", opts, 5) // CPU | NPU
            compiled = own("CompiledModel", handle("CreateCompiledModel", env, model, opts))
            val graph = handle("GetModelSubgraph", model, 0)
            for (i in buffers.indices) {
                val side = if (i == 0) "Input" else "Output"
                val tensor = handle("GetSubgraph$side", graph, 0)
                val req = handle("GetCompiledModel${side}BufferRequirements", compiled, 0, 0)
                Memory(256).use { type ->
                    call("GetRankedTensorType", tensor, type)
                    call("CreateManagedTensorBufferFromRequirements", env, type, req, buffers[i])
                    own("TensorBuffer", buffers[i].getPointer(0))
                }
            }
        }
        fun predict(input: FloatArray, output: FloatArray) {
            val src = buffers[0].getPointer(0)
            val dst = buffers[1].getPointer(0)
            val write = handleLock(src, 1)
            try { write.write(0, input, 0, input.size) } finally { call("UnlockTensorBuffer", src) }
            call("RunCompiledModel", compiled, 0, 1L, buffers[0], 1L, buffers[1])
            val read = handleLock(dst, 0)
            try { read.read(0, output, 0, output.size) } finally { call("UnlockTensorBuffer", dst) }
        }
        private fun handleLock(buffer: Pointer, mode: Int): Pointer = Memory(8).use {
            call("LockTensorBuffer", buffer, it, mode)
            it.getPointer(0)
        }
        override fun close() {
            for ((name, ptr) in owned) lib.getFunction("LiteRtDestroy$name").invokeVoid(arrayOf(ptr))
            buffers.forEach { it.close() }
        }
    }
}
