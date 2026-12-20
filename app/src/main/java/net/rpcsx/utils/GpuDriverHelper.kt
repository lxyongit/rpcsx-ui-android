package net.rpcsx.utils

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import net.rpcsx.R
import net.rpcsx.RPCSX
import java.util.zip.ZipFile
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.io.InputStream

private const val GPU_DRIVER_DIRECTORY = "gpu_drivers"
private const val GPU_DRIVER_FILE_REDIRECT_DIR = "gpu/vk_file_redirect"
private const val GPU_DRIVER_INSTALL_TEMP_DIR = "driver_temp"
private const val GPU_DRIVER_META_FILE = "meta.json"
private const val TAG = "GPUDriverHelper"

object GpuDriverHelper {
    fun getInstalledDrivers(context: Context): Map<File, GpuDriverMetadata> {
        val gpuDriverDir = getDriversDirectory(context)

        // A map between the driver location and its metadata
        val driverMap = mutableMapOf<File, GpuDriverMetadata>()
        driverMap[File("/system/vendor")] = getSystemDriverMetadata()

        gpuDriverDir.listFiles()?.forEach { entry ->
            // Delete any files that aren't a directory
            if (!entry.isDirectory) {
                entry.delete()
                return@forEach
            }

            val metadataFile = File(entry.canonicalPath, GPU_DRIVER_META_FILE)
            // Delete entries without metadata
            if (!metadataFile.exists()) {
                entry.delete()
                return@forEach
            }

            try {
                driverMap[entry] = GpuDriverMetadata.deserialize(metadataFile)
            } catch (e: SerializationException) {
                Log.w(
                    TAG,
                    "Failed to load gpu driver metadata for ${entry.name}, skipping\n${e.message}"
                )
            }
        }

        return driverMap
    }

    private fun getSystemDriverMetadata(): GpuDriverMetadata {
        return GpuDriverMetadata(
            name = "Default",
            author = "",
            packageVersion = "",
            vendor = "",
            driverVersion = "",
            minApi = 0,
            description = "The driver provided by your device system",
            libraryName = ""
        )
    }

    @Synchronized
    fun installDriver(context: Context, stream: InputStream): GpuDriverInstallResult {
        val installTempDir =
            File(context.cacheDir.canonicalPath, GPU_DRIVER_INSTALL_TEMP_DIR).apply {
                deleteRecursively()
            }

        try {
            ZipUtil.unzip(stream, installTempDir)
        } catch (e: Exception) {
            e.printStackTrace()
            installTempDir.deleteRecursively()
            return GpuDriverInstallResult.InvalidArchive
        }

        return installUnpackedDriver(context, installTempDir)
    }

    @Synchronized
    fun installDriver(context: Context, file: File): GpuDriverInstallResult {
        val installTempDir =
            File(context.cacheDir.canonicalPath, GPU_DRIVER_INSTALL_TEMP_DIR).apply {
                deleteRecursively()
            }

        try {
            ZipUtil.unzip(file, installTempDir)
        } catch (e: Exception) {
            e.printStackTrace()
            installTempDir.deleteRecursively()
            return GpuDriverInstallResult.InvalidArchive
        }

        return installUnpackedDriver(context, installTempDir)
    }

    private fun installUnpackedDriver(context: Context, unpackDir: File): GpuDriverInstallResult {
        val cleanup = {
            unpackDir.deleteRecursively()
        }

        // Check that the metadata file exists
        val metadataFile = File(unpackDir, GPU_DRIVER_META_FILE)
        if (!metadataFile.isFile) {
            cleanup()
            return GpuDriverInstallResult.MissingMetadata
        }

        // Check that the driver metadata is valid
        val driverMetadata = try {
            GpuDriverMetadata.deserialize(metadataFile)
        } catch (_: SerializationException) {
            cleanup()
            return GpuDriverInstallResult.InvalidMetadata
        }

        // Check that the device satisfies the driver's minimum Android version requirements
        if (Build.VERSION.SDK_INT < driverMetadata.minApi) {
            cleanup()
            return GpuDriverInstallResult.UnsupportedAndroidVersion
        }

        // Check that the driver is not already installed
        val installedDrivers = getInstalledDrivers(context)
        val finalInstallDir = File(getDriversDirectory(context), driverMetadata.label)
        if (installedDrivers[finalInstallDir] != null) {
            cleanup()
            return GpuDriverInstallResult.AlreadyInstalled
        }

        // Move the driver files to the final location
        if (!unpackDir.renameTo(finalInstallDir)) {
            cleanup()
            throw IOException("Failed to create directory ${finalInstallDir.name}")
        }

        return GpuDriverInstallResult.Success
    }

    @Synchronized
    fun installAndSelectDriver(context: Context, file: File) {
        val metadata = ZipFile(file).use { archive ->
            val entry = archive.getEntry(GPU_DRIVER_META_FILE)
                ?: throw IOException(context.getString(R.string.gpu_driver_missing_metadata))
            val temporaryMetadata = File.createTempFile("gpu-meta-", ".json", context.cacheDir)
            try {
                archive.getInputStream(entry).use { input ->
                    temporaryMetadata.outputStream().use { input.copyTo(it) }
                }
                GpuDriverMetadata.deserialize(temporaryMetadata)
            } finally {
                temporaryMetadata.delete()
            }
        }
        val result = installDriver(context, file)
        if (result != GpuDriverInstallResult.Success && result != GpuDriverInstallResult.AlreadyInstalled) {
            throw IOException(context.getString(installResultMessage(result)))
        }
        val installed = getInstalledDrivers(context).entries.firstOrNull { it.value == metadata }
            ?: throw IOException(context.getString(R.string.gpu_driver_not_found))
        check(File(installed.key, metadata.libraryName).isFile) {
            context.getString(R.string.gpu_driver_missing_library)
        }
        check(RPCSX.instance.setCustomDriver(installed.key.path, metadata.libraryName, RPCSX.nativeLibDirectory)) {
            context.getString(R.string.failed_to_load_selected_driver)
        }
        GeneralSettings["selected_gpu_driver"] = metadata.label
        GeneralSettings["gpu_driver_path"] = installed.key.path
        GeneralSettings["gpu_driver_name"] = metadata.libraryName
        GeneralSettings.sync()
    }

    fun getLibraryName(context: Context, driverLabel: String): String {
        val driverDir = File(getDriversDirectory(context), driverLabel)
        val metadataFile = File(driverDir, GPU_DRIVER_META_FILE)
        return try {
            GpuDriverMetadata.deserialize(metadataFile).libraryName
        } catch (_: SerializationException) {
            Log.w(
                TAG,
                "Failed to load library name for driver ${driverLabel}, driver may not exist or have invalid metadata"
            )
            ""
        }
    }

    fun ensureFileRedirectDir(context: Context) {
        File(context.getExternalFilesDir(null), GPU_DRIVER_FILE_REDIRECT_DIR).apply {
            if (!isDirectory) {
                delete()
                mkdirs()
            }
        }
    }

    private fun getDriversDirectory(context: Context) =
        File(context.filesDir.canonicalPath, GPU_DRIVER_DIRECTORY).apply {
            // Create the directory if it doesn't exist
            if (!isDirectory) {
                delete()
                mkdirs()
            }
        }

    @StringRes
    fun installResultMessage(result: GpuDriverInstallResult): Int = when (result) {
        GpuDriverInstallResult.Success -> R.string.gpu_driver_installed
        GpuDriverInstallResult.InvalidArchive -> R.string.gpu_driver_invalid_archive
        GpuDriverInstallResult.MissingMetadata -> R.string.gpu_driver_missing_metadata
        GpuDriverInstallResult.InvalidMetadata -> R.string.gpu_driver_invalid_metadata
        GpuDriverInstallResult.UnsupportedAndroidVersion -> R.string.gpu_driver_unsupported_android
        GpuDriverInstallResult.AlreadyInstalled -> R.string.gpu_driver_already_installed
    }
}

enum class GpuDriverInstallResult {
    Success, InvalidArchive, MissingMetadata, InvalidMetadata, UnsupportedAndroidVersion, AlreadyInstalled,
}
