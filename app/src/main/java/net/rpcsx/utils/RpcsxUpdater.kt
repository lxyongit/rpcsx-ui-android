package net.rpcsx.utils

import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import net.rpcsx.MainActivity
import kotlinx.serialization.json.Json
import net.rpcsx.R
import net.rpcsx.RPCSX
import net.rpcsx.dialogs.AlertDialogQueue
import net.rpcsx.dialogs.AlertDialogQueue.asString
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess


object RpcsxUpdater {
    private val updateApiUrl: String
        get() = "${ServiceEndpoints.apiBase}/app/rpcsx"
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.MINUTES)
        .build()

    @Serializable
    private data class RpcsxUpdateResponse(
        val data: RpcsxUpdateData? = null,
        val success: Boolean,
        val msg: String? = null,
        val code: Int? = null,
    )

    @Serializable
    private data class RpcsxUpdateData(
        val base: String,
        val version: String,
    )

    private data class UpdatePackageInfo(
        val releaseVersion: String,
        val downloadUrl: String,
        val fileVersion: String,
    )

    private sealed class DownloadResult {
        data object Success : DownloadResult()
        data class Error(val message: String?) : DownloadResult()
    }

    private fun resolveLaunchIntent(context: Context): Intent? {
        return Intent.makeRestartActivityTask(
            android.content.ComponentName(context, MainActivity::class.java)
        ).apply {
            action = "net.rpcsx.action.RESTART"
            removeCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun getCurrentVersion(): String? {
        if (RPCSX.activeLibrary.value == null) {
            return null
        }

        return "v" + RPCSX.instance.getVersion().trim().removeSuffix(" Draft").trim() + "-" + GeneralSettings["rpcsx_installed_arch"]
    }

    fun getFileArch(file: File): String? {
        val parts = file.name.removeSuffix(".so").split("_")
        if (parts.size != 3) {
            return null
        }

        return parts[1]
    }
    fun getFileVersion(file: File): String? {
        val parts = file.name.removeSuffix(".so").split("_")
        if (parts.size != 3) {
            return null
        }
        val arch = parts[1]
        val version = parts[2]
        return "$version-$arch"
    }

    fun getAbi(): String = Build.SUPPORTED_64_BIT_ABIS[0]

    fun getArch(): String {
        return when (getAbi()) {
            "x86_64" -> "x86-64"
            else -> GeneralSettings["rpcsx_arch"] as? String ?: "armv8-a"
        }
    }

    fun setArch(arch: String) {
        GeneralSettings["rpcsx_arch"] = arch
    }

    private suspend fun fetchUpdatePackageInfo(): UpdatePackageInfo? {
        val arch = getArch()
        val assetName = "librpcsx-android-${getAbi()}-$arch.so"

        val content = withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(updateApiUrl).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext null
                    }

                    response.body.string()
                }
            } catch (_: IOException) {
                null
            }
        } ?: return null

        return try {
            val payload = json.decodeFromString<RpcsxUpdateResponse>(content)
            val updateData = payload.data ?: return null
            val fileVersion = "v${updateData.version}"
            val baseUrl = updateData.base.ensureSuffix("/")

            UpdatePackageInfo(
                releaseVersion = "$fileVersion-$arch",
                downloadUrl = baseUrl + assetName,
                fileVersion = fileVersion,
            )
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun downloadAsset(
        assetUrl: String,
        destinationFile: File,
        progressCallback: (Long, Long) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(assetUrl).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext DownloadResult.Error(response.message)
                }

                val body = response.body
                val inputStream = body.byteStream()
                val totalBytes = body.contentLength().takeIf { it >= 0 } ?: 0L

                destinationFile.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var downloadedBytes = 0L

                    while (true) {
                        val read = inputStream.read(buffer)
                        if (read == -1) {
                            break
                        }

                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        progressCallback(downloadedBytes, totalBytes)
                    }
                    output.flush()
                }
            }

            DownloadResult.Success
        } catch (e: Exception) {
            DownloadResult.Error(e.message ?: "Unknown error")
        }
    }

    suspend fun checkForUpdate(): String? {
        val updateInfo = fetchUpdatePackageInfo() ?: return null

        if (RPCSX.activeLibrary.value == null) {
            return updateInfo.releaseVersion
        }

        if (getCurrentVersion() != updateInfo.releaseVersion && updateInfo.releaseVersion != GeneralSettings["rpcsx_bad_version"]) {
            return updateInfo.releaseVersion
        }

        return null
    }

    suspend fun downloadUpdate(destinationDir: File, progressCallback: (Long, Long) -> Unit): File? {
        val arch = getArch()
        val updateInfo = fetchUpdatePackageInfo()

        if (updateInfo == null) {
            AlertDialogQueue.showDialog(R.string.failed_to_download_rpcsx, R.string.failed_to_fetch_rpcsx_download_info)
            return null
        }

        if (updateInfo.releaseVersion != getCurrentVersion()) {
            val target = File(destinationDir, "librpcsx-android_${arch}_${updateInfo.fileVersion}.so")

            if (target.exists()) {
                return target
            }

            val tmp = File(destinationDir, "librpcsx.so.tmp")
            if (tmp.exists()) {
                withContext(Dispatchers.IO) {
                    tmp.delete()
                }
            }

            withContext(Dispatchers.IO) {
                tmp.createNewFile()
            }

            tmp.deleteOnExit()

            when (val downloadStatus = downloadAsset(updateInfo.downloadUrl, tmp, progressCallback)) {
                is DownloadResult.Success -> {
                    withContext(Dispatchers.IO) {
                        tmp.renameTo(target)
                    }
                    return target
                }

                is DownloadResult.Error ->
                    AlertDialogQueue.showDialog(
                        title = R.string.failed_to_download_rpcsx.asString(),
                        message = downloadStatus.message ?: R.string.unexpected_error.asString()
                    )
            }
        }

        return null
    }

    fun installUpdate(context: Context, updateFile: File): Boolean {
        fun restart(): Boolean {
            GeneralSettings.sync()

            val launchIntent = resolveLaunchIntent(context)
            if (launchIntent == null) {
                AlertDialogQueue.showDialog(
                    title = context.getString(R.string.failed_to_update_rpcsx),
                    message = context.getString(R.string.unexpected_error)
                )
                return false
            }

            context.startActivity(launchIntent)
            exitProcess(0)
            return true
        }

        val prevLibrary = GeneralSettings["rpcsx_library"] as? String
        val prevArch = GeneralSettings["rpcsx_installed_arch"] as? String
        GeneralSettings["rpcsx_library"] = updateFile.toString()
        GeneralSettings["rpcsx_update_status"] = null
        GeneralSettings["rpcsx_installed_arch"] = getFileArch(updateFile)

        if (prevLibrary == null) {
            return restart()
        }

        GeneralSettings["rpcsx_prev_library"] = prevLibrary
        GeneralSettings["rpcsx_prev_installed_arch"] = prevArch
        AlertDialogQueue.showDialog(
            title = context.getString(R.string.rpcsx_update_available),
            message = context.getString(R.string.restart_ui_to_apply_change),
            onConfirm = { restart() }
        )
        return true
    }

    private fun String.ensureSuffix(suffix: String): String {
        return if (endsWith(suffix)) this else this + suffix
    }
}
