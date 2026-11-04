package net.rpcsx.utils

import android.content.Context
import android.os.Environment
import android.opengl.EGL14
import android.opengl.GLES20
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.rpcsx.RPCSX
import net.rpcsx.StoragePermission
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object DefaultGpuDriver {
    private const val COMPLETED = "default_gpu_driver_configured"
    private val mutex = Mutex()

    suspend fun configure(context: Context, progress: (Long, Long) -> Unit) = mutex.withLock {
        if (GeneralSettings[COMPLETED] == true || GeneralSettings["selected_gpu_driver"] != null) {
            return@withLock
        }
        withContext(Dispatchers.IO) {
            if (!RPCSX.instance.supportsCustomDriverLoading()) return@withContext
            val renderer = systemRenderer()
            val model = Regex("Adreno\\s*(?:\\(TM\\))?\\s*(?:A)?(\\d{3,4})", RegexOption.IGNORE_CASE)
                .find(renderer)?.groupValues?.get(1) ?: return@withContext
            check(StoragePermission.isGranted(context)) { "All files access is required to configure the GPU driver" }
            val key = if (model.startsWith("6") || model.startsWith("7")) "67" else "default"
            progress(0, 0)
            val config = connection(URL("${ServiceEndpoints.apiBase}/app/config?key=gpus_default"))
            val driverUrl = try {
                check(config.responseCode in 200..299) { "Failed to fetch default GPU driver configuration" }
                config.inputStream.bufferedReader().use { reader ->
                    val response = JSONObject(reader.readText())
                    check(response.optBoolean("success") && response.optInt("code", -1) == 200) {
                        response.optString("msg").takeIf { it.isNotBlank() }
                            ?: "Failed to fetch default GPU driver configuration"
                    }
                    val drivers = response.optJSONObject("data")
                        ?: error("Default GPU driver configuration data is missing")
                    (drivers.opt(key) as? String)?.trim().orEmpty()
                }
            } finally {
                config.disconnect()
            }
            check(driverUrl.isNotEmpty()) { "Default GPU driver URL is missing for $renderer" }
            val url = URL(driverUrl)
            check(url.protocol == "https" || url.protocol == "http") { "Invalid GPU driver URL" }
            val filename = android.net.Uri.decode(url.path.substringAfterLast('/'))
            check(filename.isNotBlank() && filename != "." && filename != ".." &&
                !filename.contains('/') && !filename.contains('\\')) { "Invalid GPU driver filename" }
            val directory = File(Environment.getExternalStorageDirectory(), "rwEmulator/gpu")
            check(directory.isDirectory || directory.mkdirs()) { "Cannot create GPU download directory" }
            val target = File(directory, filename)
            if (!target.isFile || target.length() == 0L) {
                val temporary = File.createTempFile("gpu-download-", ".part", directory)
                val download = connection(url)
                try {
                    check(download.responseCode in 200..299) { "GPU driver download failed: HTTP ${download.responseCode}" }
                    val total = download.contentLengthLong
                    var current = 0L
                    var lastPercent = -1
                    progress(current, total)
                    download.inputStream.use { input ->
                        temporary.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                current += count
                                val percent = if (total > 0) (current.toDouble() * 100 / total).toInt() else -1
                                if (percent != lastPercent) {
                                    progress(current, total)
                                    lastPercent = percent
                                }
                            }
                        }
                    }
                    check(current > 0 && (total <= 0 || current == total)) { "Incomplete GPU driver download" }
                    currentCoroutineContext().ensureActive()
                    check(temporary.renameTo(target)) { "Cannot save GPU driver download" }
                } finally {
                    download.disconnect()
                    temporary.delete()
                }
            }
            currentCoroutineContext().ensureActive()
            // A manual selection made while downloading takes precedence.
            if (GeneralSettings["selected_gpu_driver"] != null) return@withContext
            progress(0, 0)
            GpuDriverHelper.installAndSelectDriver(context, target)
            GeneralSettings[COMPLETED] = true
            GeneralSettings.sync()
        }
    }

    private fun connection(url: URL) = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 30000
    }

    // Query the system GL driver, even if the emulator currently uses a custom Vulkan driver.
    private fun systemRenderer(): String {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "Cannot query system GPU" }
        check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0)) { "Cannot initialize GPU query" }
        var context = EGL14.EGL_NO_CONTEXT
        var surface = EGL14.EGL_NO_SURFACE
        try {
            val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
            ), 0, configs, 0, 1, count, 0) && count[0] > 0) { "Cannot query GPU configuration" }
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "Cannot read GPU model" }
            return GLES20.glGetString(GLES20.GL_RENDERER).orEmpty()
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }
}
