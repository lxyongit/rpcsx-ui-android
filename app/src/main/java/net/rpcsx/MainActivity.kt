package net.rpcsx

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.net.Uri
import android.util.Log
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.rpcsx.dialogs.AlertDialogQueue
import net.rpcsx.ui.navigation.AppNavHost
import net.rpcsx.utils.EmulatorLocale
import net.rpcsx.utils.GpuDriverHelper
import net.rpcsx.utils.FileUtil
import net.rpcsx.utils.GeneralSettings.boolean
import net.rpcsx.utils.GeneralSettings.string
import net.rpcsx.utils.GeneralSettings
import net.rpcsx.utils.GitHub
import net.rpcsx.utils.RpcsxUpdater
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

data class HostLaunchRequest(
    val bootIsoPath: String?,
    val gameDirPath: String?,
    val installFiles: List<String>,
    val installOnly: Boolean,
    val openSettings: Boolean,
    val deleteGameAndData: Boolean,
    val initialRoute: String?,
    val installDriverPath: String?,
)

data class BridgeProgressDialogState(
    val title: String,
    val message: String,
    val current: Long,
    val max: Long,
)

class MainActivity : ComponentActivity() {
    private var unregisterUsbEventListener: () -> Unit = {}
    private var bridgeRequestWatcher: Job? = null

    companion object {
        private const val HOST_ACTION_OPEN_RPCSX_GAME = "com.gzhuaiyun.retro.action.OPEN_RPCSX_GAME"
        private const val EXTRA_BOOT_ISO_PATH = "bootIsoPath"
        private const val EXTRA_GAME_DIR_PATH = "gameDirPath"
        private const val EXTRA_INSTALL_FILES = "installFiles"
        private const val EXTRA_INSTALL_ONLY = "installOnly"
        private const val EXTRA_OPEN_SETTINGS = "openSettings"
        private const val EXTRA_DELETE_GAME_AND_DATA = "deleteGameAndData"
        private const val EXTRA_DELETE_COMPLETED = "deleteGameAndDataCompleted"
        private const val EXTRA_INITIAL_ROUTE = "initialRoute"
        private const val EXTRA_INSTALL_DRIVER_PATH = "installDriverPath"
        private const val PREF_PENDING_HOST_REQUEST = "pending_host_request"
        private const val PREF_PENDING_HOST_BOOT_ISO_PATH = "pending_host_boot_iso_path"
        private const val PREF_PENDING_HOST_GAME_DIR_PATH = "pending_host_game_dir_path"
        private const val PREF_PENDING_HOST_INSTALL_FILES = "pending_host_install_files"
        private const val PREF_PENDING_HOST_INSTALL_ONLY = "pending_host_install_only"
        private const val PREF_PENDING_HOST_OPEN_SETTINGS = "pending_host_open_settings"
        private const val PREF_PENDING_HOST_DELETE_GAME_AND_DATA = "pending_host_delete_game_and_data"
        private const val PREF_PENDING_HOST_INITIAL_ROUTE = "pending_host_initial_route"
        private const val PREF_PENDING_HOST_INSTALL_DRIVER_PATH = "pending_host_install_driver_path"
        private const val RPCSX_INSTALLED_MARKER_FILE = "rpcsx_installed_game_dir"
        private const val RPCSX_INSTALLED_MARKER_FILE_HIDDEN = ".rpcsx_installed_game_dir"
        private const val BUNDLED_RAPS_ASSET = "raps.zip"
        private const val BUNDLED_RAPS_TARGET_USER = "00000001"
        private const val BUNDLED_RAPS_MARKER_FILE = ".bundled_raps_installed"

        val bridgeProgressDialogState = mutableStateOf<BridgeProgressDialogState?>(null)
        val bridgeStartDestination = mutableStateOf("games")
        val bridgeInstallDriverPath = mutableStateOf<String?>(null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (isDesktopLaunch(intent)) {
            finishAndRemoveTask()
            return
        }

        GeneralSettings.init(this)
        cacheIncomingHostRequest(intent)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        if (!RPCSX.initialized) {
            StoragePermission.requestPermission(this)
            Permission.PostNotifications.requestPermission(this)

            with(getSystemService(NOTIFICATION_SERVICE) as NotificationManager) {
                val channel = NotificationChannel(
                    "rpcsx-progress",
                    getString(R.string.installation_progress),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }

                createNotificationChannel(channel)
            }

            RPCSX.rootDirectory = applicationContext.getExternalFilesDir(null).toString()
            if (!RPCSX.rootDirectory.endsWith("/")) {
                RPCSX.rootDirectory += "/"
            }

            UserRepository.ensureStorageLayout()
            maybeExtractBundledRaps()

            lifecycleScope.launch {
                GameRepository.load()
            }

            FirmwareRepository.load()
            GitHub.initialize(this)

            var rpcsxLibrary = GeneralSettings["rpcsx_library"] as? String
            val rpcsxUpdateStatus = GeneralSettings["rpcsx_update_status"]
            val rpcsxPrevLibrary = GeneralSettings["rpcsx_prev_library"] as? String

            if (rpcsxLibrary != null) {
                if (rpcsxUpdateStatus == false && rpcsxPrevLibrary != null) {
                    GeneralSettings["rpcsx_library"] = rpcsxPrevLibrary
                    GeneralSettings["rpcsx_installed_arch"] = GeneralSettings["rpcsx_prev_installed_arch"]
                    GeneralSettings["rpcsx_prev_installed_arch"] = null
                    GeneralSettings["rpcsx_prev_library"] = null
                    GeneralSettings["rpcsx_bad_version"] = RpcsxUpdater.getFileVersion(File(rpcsxLibrary))
                    GeneralSettings.sync()

                    File(rpcsxLibrary).delete()
                    rpcsxLibrary = rpcsxPrevLibrary

                    AlertDialogQueue.showDialog(
                        getString(R.string.failed_to_update_rpcsx),
                        getString(R.string.failed_to_load_new_version)
                    )
                } else if (rpcsxUpdateStatus == null) {
                    GeneralSettings["rpcsx_update_status"] = false
                    GeneralSettings.sync()
                }

                RPCSX.openLibrary(rpcsxLibrary)
            }

            val nativeLibraryDir =
                packageManager.getApplicationInfo(packageName, 0).nativeLibraryDir
            RPCSX.nativeLibDirectory = nativeLibraryDir

            if (RPCSX.activeLibrary.value != null &&
                RPCSX.instance.initialize(RPCSX.rootDirectory, UserRepository.getUserFromSettings())) {
                val gpuDriverPath = GeneralSettings["gpu_driver_path"] as? String
                val gpuDriverName = GeneralSettings["gpu_driver_name"] as? String

                if (gpuDriverPath != null && gpuDriverName != null) {
                    RPCSX.instance.setCustomDriver(gpuDriverPath, gpuDriverName, nativeLibraryDir)
                }

                lifecycleScope.launch {
                    UserRepository.load()
                }

                RPCSX.initialized = true

                thread {
                    RPCSX.instance.startMainThreadProcessor()
                }

                thread {
                    RPCSX.instance.processCompilationQueue()
                }

                GeneralSettings["rpcsx_update_status"] = true
                if (rpcsxPrevLibrary != null) {
                    if (rpcsxLibrary != rpcsxPrevLibrary) {
                        File(rpcsxPrevLibrary).delete()
                    }

                    GeneralSettings["rpcsx_prev_library"] = null
                    GeneralSettings["rpcsx_prev_installed_arch"] = null
                    GeneralSettings.sync()
                }
            }

            val updateFile = File(RPCSX.rootDirectory + "cache", "rpcsx-${BuildConfig.Version}.apk")
            if (updateFile.exists()) {
                updateFile.delete()
            }
        }

        EmulatorLocale.initializeIfNeeded(this)

        setContent {
            RPCSXTheme {
                val progressDialogState by bridgeProgressDialogState

                AppNavHost(startDestination = bridgeStartDestination.value)

                progressDialogState?.let { dialogState ->
                    AlertDialog(
                        onDismissRequest = {},
                        title = { Text(dialogState.title) },
                        text = {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(dialogState.message)
                                Spacer(modifier = Modifier.height(12.dp))
                                if (dialogState.max > 0L) {
                                    LinearProgressIndicator(
                                        { dialogState.current / dialogState.max.toFloat() },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else {
                                    CircularProgressIndicator()
                                }
                            }
                        },
                        confirmButton = {},
                    )
                }
            }
        }

        maybeStartHostBridgeWatcher()

        if (RPCSX.activeLibrary.value != null) {
            unregisterUsbEventListener = listenUsbEvents(this)
        } else {
            unregisterUsbEventListener = {}
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (isDesktopLaunch(intent)) {
            finishAndRemoveTask()
            return
        }
        setIntent(intent)
        cacheIncomingHostRequest(intent)
        maybeStartHostBridgeWatcher()
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        EmulatorLocale.initializeIfNeeded(this)
        maybeExtractBundledRaps()
        maybeStartHostBridgeWatcher()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (isFinishing) return
        EmulatorLocale.initializeIfNeeded(this)
        maybeExtractBundledRaps()
        maybeStartHostBridgeWatcher()
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterUsbEventListener()
    }

    private fun isDesktopLaunch(intent: android.content.Intent?): Boolean =
        intent?.action == android.content.Intent.ACTION_MAIN &&
            intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER)

    private fun cacheIncomingHostRequest(intent: android.content.Intent?) {
        if (intent == null) {
            return
        }

        if (intent.action == android.content.Intent.ACTION_VIEW &&
            intent.data?.scheme == "retrosdk" && intent.data?.host == "setGPU") {
            val driverPath = intent.getStringExtra("path")
            if (driverPath.isNullOrBlank() || !File(driverPath).isAbsolute) {
                AlertDialogQueue.showDialog(R.string.unexpected_error, R.string.gpu_driver_path_must_be_absolute)
                return
            }
            intent.putExtra(EXTRA_INSTALL_DRIVER_PATH, driverPath)
            intent.putExtra(EXTRA_INITIAL_ROUTE, "drivers")
        }

        val bootIsoPath = intent.getStringExtra(EXTRA_BOOT_ISO_PATH)?.trim().takeUnless { it.isNullOrEmpty() }
        val gameDirPath = intent.getStringExtra(EXTRA_GAME_DIR_PATH)?.trim().takeUnless { it.isNullOrEmpty() }
        val installFiles = intent.getStringArrayListExtra(EXTRA_INSTALL_FILES)
            ?.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        val installOnly = intent.getBooleanExtra(EXTRA_INSTALL_ONLY, false)
        val openSettings = intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)
        val deleteGameAndData = intent.getBooleanExtra(EXTRA_DELETE_GAME_AND_DATA, false)
        val initialRoute = intent.getStringExtra(EXTRA_INITIAL_ROUTE)?.trim().takeUnless { it.isNullOrEmpty() }
        val installDriverPath = intent.getStringExtra(EXTRA_INSTALL_DRIVER_PATH)?.trim().takeUnless { it.isNullOrEmpty() }
        val isBridgeIntent = intent.action == HOST_ACTION_OPEN_RPCSX_GAME ||
            bootIsoPath != null ||
            gameDirPath != null ||
            installFiles.isNotEmpty() ||
            openSettings ||
            deleteGameAndData ||
            initialRoute != null ||
            installDriverPath != null

        if (!isBridgeIntent) {
            return
        }

        savePendingHostRequest(
            HostLaunchRequest(
                bootIsoPath = bootIsoPath,
                gameDirPath = gameDirPath,
                installFiles = installFiles,
                installOnly = installOnly,
                openSettings = openSettings,
                deleteGameAndData = deleteGameAndData,
                initialRoute = initialRoute,
                installDriverPath = installDriverPath,
            )
        )
        when {
            !initialRoute.isNullOrBlank() -> bridgeStartDestination.value = initialRoute
            openSettings -> bridgeStartDestination.value = "settings"
        }
        if (!installDriverPath.isNullOrBlank()) {
            bridgeInstallDriverPath.value = installDriverPath
        }
    }

    private fun savePendingHostRequest(request: HostLaunchRequest) {
        GeneralSettings[PREF_PENDING_HOST_REQUEST] = true
        GeneralSettings[PREF_PENDING_HOST_BOOT_ISO_PATH] = request.bootIsoPath
        GeneralSettings[PREF_PENDING_HOST_GAME_DIR_PATH] = request.gameDirPath
        GeneralSettings[PREF_PENDING_HOST_INSTALL_FILES] = request.installFiles.joinToString("\n")
        GeneralSettings[PREF_PENDING_HOST_INSTALL_ONLY] = request.installOnly
        GeneralSettings[PREF_PENDING_HOST_OPEN_SETTINGS] = request.openSettings
        GeneralSettings[PREF_PENDING_HOST_DELETE_GAME_AND_DATA] = request.deleteGameAndData
        GeneralSettings[PREF_PENDING_HOST_INITIAL_ROUTE] = request.initialRoute
        GeneralSettings[PREF_PENDING_HOST_INSTALL_DRIVER_PATH] = request.installDriverPath
        GeneralSettings.sync()
    }

    private fun loadPendingHostRequest(): HostLaunchRequest? {
        if (!(GeneralSettings[PREF_PENDING_HOST_REQUEST]).boolean()) {
            return null
        }

        val installFiles = (GeneralSettings[PREF_PENDING_HOST_INSTALL_FILES]).string()
            .split('\n')
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }

        return HostLaunchRequest(
            bootIsoPath = (GeneralSettings[PREF_PENDING_HOST_BOOT_ISO_PATH] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            gameDirPath = (GeneralSettings[PREF_PENDING_HOST_GAME_DIR_PATH] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            installFiles = installFiles,
            installOnly = (GeneralSettings[PREF_PENDING_HOST_INSTALL_ONLY]).boolean(),
            openSettings = (GeneralSettings[PREF_PENDING_HOST_OPEN_SETTINGS]).boolean(),
            deleteGameAndData = (GeneralSettings[PREF_PENDING_HOST_DELETE_GAME_AND_DATA]).boolean(),
            initialRoute = (GeneralSettings[PREF_PENDING_HOST_INITIAL_ROUTE] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            installDriverPath = (GeneralSettings[PREF_PENDING_HOST_INSTALL_DRIVER_PATH] as? String)?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private fun clearPendingHostRequest() {
        GeneralSettings[PREF_PENDING_HOST_REQUEST] = false
        GeneralSettings[PREF_PENDING_HOST_BOOT_ISO_PATH] = null
        GeneralSettings[PREF_PENDING_HOST_GAME_DIR_PATH] = null
        GeneralSettings[PREF_PENDING_HOST_INSTALL_FILES] = null
        GeneralSettings[PREF_PENDING_HOST_INSTALL_ONLY] = null
        GeneralSettings[PREF_PENDING_HOST_OPEN_SETTINGS] = null
        GeneralSettings[PREF_PENDING_HOST_DELETE_GAME_AND_DATA] = null
        GeneralSettings[PREF_PENDING_HOST_INITIAL_ROUTE] = null
        GeneralSettings[PREF_PENDING_HOST_INSTALL_DRIVER_PATH] = null
        GeneralSettings.sync()
    }

    private fun maybeStartHostBridgeWatcher() {
        if (bridgeRequestWatcher?.isActive == true) {
            return
        }

        val pendingRequest = loadPendingHostRequest() ?: return
        when {
            !pendingRequest.initialRoute.isNullOrBlank() -> bridgeStartDestination.value = pendingRequest.initialRoute
            pendingRequest.openSettings -> bridgeStartDestination.value = "settings"
        }
        if (!pendingRequest.installDriverPath.isNullOrBlank()) {
            bridgeInstallDriverPath.value = pendingRequest.installDriverPath
        }

        bridgeRequestWatcher = lifecycleScope.launch {
            while (true) {
                val request = loadPendingHostRequest() ?: break

                if (isHostRequestReady()) {
                    processHostRequest(request)
                    break
                }

                delay(500)
            }
        }
    }

    private fun isHostRequestReady(): Boolean {
        if (!StoragePermission.isGranted(this)) {
            return false
        }

        if (!RPCSX.initialized || RPCSX.activeLibrary.value == null) {
            return false
        }

        EmulatorLocale.initializeIfNeeded(this)

        if (FirmwareRepository.progressChannel.value != null) {
            return false
        }

        return FirmwareRepository.version.value != null
    }

    private suspend fun processHostRequest(request: HostLaunchRequest) {
        try {
            if (request.deleteGameAndData) {
                val deleted = handleHostDeleteRequest(request)
                clearPendingHostRequest()
                setResult(
                    if (deleted) RESULT_OK else RESULT_CANCELED,
                    android.content.Intent().putExtra(EXTRA_DELETE_COMPLETED, deleted),
                )
                finish()
                return
            }

            if (request.openSettings && request.installFiles.isEmpty() && request.gameDirPath.isNullOrBlank() && request.bootIsoPath.isNullOrBlank()) {
                clearPendingHostRequest()
                bridgeStartDestination.value = request.initialRoute ?: "settings"
                return
            }

            var launchGamePath = request.bootIsoPath ?: request.gameDirPath
            if (request.installFiles.isNotEmpty()) {
                val baselinePaths = collectKnownGamePaths()
                launchGamePath = installHostPackages(request, baselinePaths) ?: launchGamePath
                launchGamePath?.let { installedPath ->
                    writeInstalledMarkerFiles(request.installFiles, installedPath)
                }
            }

            if (!request.installOnly && !launchGamePath.isNullOrBlank() && !request.installDriverPath.isNullOrBlank()) {
                bridgeProgressDialogState.value = BridgeProgressDialogState(
                    getString(R.string.configuring_gpu_driver),
                    getString(R.string.configuring_gpu_driver_description),
                    0, 0,
                )
                try {
                    withContext(Dispatchers.IO) {
                        GpuDriverHelper.installAndSelectDriver(this@MainActivity, File(request.installDriverPath))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("GpuDriver", "Requested GPU driver setup failed; continuing with current driver", e)
                } finally {
                    bridgeInstallDriverPath.value = null
                }
            }

            clearPendingHostRequest()
            if (!request.installOnly && !launchGamePath.isNullOrBlank()) {
                startActivity(
                    android.content.Intent(this, RPCSXActivity::class.java).apply {
                        putExtra("path", launchGamePath)
                    }
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            clearPendingHostRequest()
            AlertDialogQueue.showDialog(
                getString(R.string.unexpected_error),
                e.message ?: getString(R.string.unexpected_error),
            )
        } finally {
            bridgeProgressDialogState.value = null
            bridgeRequestWatcher = null
        }
    }

    private suspend fun handleHostDeleteRequest(request: HostLaunchRequest): Boolean {
        val gameDirPath = request.gameDirPath?.trim().takeUnless { it.isNullOrEmpty() }
            ?: throw IllegalStateException(getString(R.string.unexpected_error))
        return deleteHostGame(gameDirPath)
    }

    private suspend fun deleteHostGame(gameDirPath: String): Boolean {
        val game = GameRepository.find(gameDirPath)
        val deleteProgress = ProgressRepository.create(this, getString(R.string.deleting_game))

        try {
            game?.addProgress(GameProgress(deleteProgress, GameProgressType.Remove))
            ProgressRepository.onProgressEvent(deleteProgress, 1, 0L)

            val path = File(gameDirPath)
            if (path.exists() && !path.deleteRecursively()) {
                ProgressRepository.onProgressEvent(
                    deleteProgress,
                    -1,
                    0,
                    getString(R.string.unexpected_error),
                )
                return false
            }

            val cacheDeleted = CompletableDeferred<Boolean>()
            FileUtil.deleteCache(
                this,
                gameDirPath.substringAfterLast("/"),
            ) { success: Boolean ->
                cacheDeleted.complete(success)
            }
            if (!cacheDeleted.await()) {
                ProgressRepository.onProgressEvent(
                    deleteProgress,
                    -1,
                    0,
                    getString(R.string.failed_to_delete_game_cache),
                )
                return false
            }

            game?.let(GameRepository::remove)
            ProgressRepository.onProgressEvent(deleteProgress, 100, 100)
            return true
        } finally {
            game?.removeProgress(GameProgressType.Remove)
            ProgressRepository.cancel(deleteProgress)
        }
    }

    private suspend fun installHostPackages(
        request: HostLaunchRequest,
        baselinePaths: Set<String>,
    ): String? {
        var installedGamePath: String? = request.gameDirPath

        request.installFiles.forEachIndexed { index, fileRef ->
            val finished = CompletableDeferred<ProgressUpdateEntry>()
            val progressId = ProgressRepository.create(
                this,
                getString(R.string.package_installation),
                silent = true,
            ) { entry ->
                val message = entry.message ?: getString(
                    R.string.installing_package_step,
                    index + 1,
                    request.installFiles.size,
                )
                bridgeProgressDialogState.value = BridgeProgressDialogState(
                    title = getString(R.string.package_installation),
                    message = message,
                    current = entry.value.coerceAtLeast(0L),
                    max = entry.max,
                )
                if (entry.isFinished() && !finished.isCompleted) {
                    finished.complete(entry)
                }
            }

            GameRepository.createGameInstallEntry(progressId)
            val installAccepted = withContext(Dispatchers.IO) {
                installHostPackageFile(
                    fileRef = fileRef,
                    progressId = progressId,
                    gamePath = installedGamePath ?: request.gameDirPath,
                )
            }
            val result = finished.await()
            if (!installAccepted || result.isFailed()) {
                throw IllegalStateException(result.message ?: getString(R.string.failed_to_install_package))
            }

            if (installedGamePath == null) {
                installedGamePath = awaitInstalledGamePath(baselinePaths)
            }
        }

        return installedGamePath ?: awaitInstalledGamePath(baselinePaths)
    }

    private fun installHostPackageFile(
        fileRef: String,
        progressId: Long,
        gamePath: String?,
    ): Boolean {
        val descriptor = openHostInstallFileDescriptor(fileRef)
        val fd = descriptor?.fd
        if (fd == null) {
            ProgressRepository.onProgressEvent(progressId, -1, 0, getString(R.string.failed_to_open_install_file))
            descriptor?.close()
            return false
        }

        return try {
            val extension = resolveInstallExtension(fileRef)
            val result = when (extension) {
                ".pkg" -> {
                    val normalizedGamePath = gamePath?.trim().takeUnless { it.isNullOrEmpty() }
                    if (normalizedGamePath != null && isInstalledHostGamePath(normalizedGamePath)) {
                        ProgressRepository.onProgressEvent(
                            progressId,
                            1,
                            1,
                            getString(R.string.package_already_installed),
                        )
                        true
                    } else {
                        RPCSX.instance.install(fd, progressId)
                    }
                }

                ".rap", ".edat" -> {
                    val normalizedGamePath = gamePath?.trim().takeUnless { it.isNullOrEmpty() }
                    if (normalizedGamePath == null) {
                        ProgressRepository.onProgressEvent(
                            progressId,
                            -1,
                            0,
                            getString(R.string.rap_requires_installed_game),
                        )
                        false
                    } else {
                        val installResult = RPCSX.instance.installKey(fd, progressId, normalizedGamePath)
                        if (!installResult) {
                            // Re-installing an existing RAP/EDAT can be reported as a failure
                            // by the native layer even though the license is already present.
                            ProgressRepository.onProgressEvent(
                                progressId,
                                1,
                                1,
                                getString(R.string.rap_already_installed),
                            )
                            true
                        } else {
                            true
                        }
                    }
                }

                else -> RPCSX.instance.install(fd, progressId)
            }
            if (!result) {
                val currentProgress = ProgressRepository.getItem(progressId)?.value
                val currentMessage = currentProgress?.message?.value
                if (currentMessage.isNullOrBlank()) {
                    ProgressRepository.onProgressEvent(progressId, -1, 0, getString(R.string.failed_to_install_package))
                }
            }
            result
        } finally {
            descriptor.close()
        }
    }

    private fun resolveInstallExtension(fileRef: String): String {
        val normalizedRef = fileRef.trim().lowercase()
        if (normalizedRef.startsWith("content://") || normalizedRef.startsWith("file://")) {
            return Uri.parse(normalizedRef).lastPathSegment
                ?.substringAfterLast('.', "")
                ?.let { if (it.isEmpty()) "" else ".${it.lowercase()}" }
                ?: ""
        }

        return File(normalizedRef).extension.let { if (it.isEmpty()) "" else ".${it.lowercase()}" }
    }

    private fun openHostInstallFileDescriptor(fileRef: String): ParcelFileDescriptor? {
        val normalizedRef = fileRef.trim()
        if (normalizedRef.isEmpty()) {
            return null
        }

        if (normalizedRef.startsWith("content://") || normalizedRef.startsWith("file://")) {
            return contentResolver.openFileDescriptor(Uri.parse(normalizedRef), "r")
        }

        val file = File(normalizedRef)
        if (!file.exists()) {
            return null
        }

        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun collectKnownGamePaths(): Set<String> {
        val repoPaths = GameRepository.list()
            .map { it.info.path }
            .filter { it != "$" }
            .toMutableSet()

        val roots = listOf(
            File(RPCSX.rootDirectory + "config/dev_hdd0/game"),
            File(RPCSX.rootDirectory + "config/games"),
        )
        roots.forEach { root ->
            root.listFiles()
                ?.filter { it.isDirectory }
                ?.mapTo(repoPaths) { it.absolutePath }
        }
        return repoPaths
    }

    private fun isInstalledHostGamePath(gamePath: String): Boolean {
        val normalizedGamePath = gamePath.trim()
        if (normalizedGamePath.isEmpty()) {
            return false
        }

        if (GameRepository.find(normalizedGamePath) != null) {
            return true
        }

        return File(normalizedGamePath).isDirectory
    }

    private suspend fun awaitInstalledGamePath(baselinePaths: Set<String>): String? {
        repeat(20) {
            GameRepository.queueRefresh()
            delay(300)
            val currentPaths = collectKnownGamePaths()
            currentPaths.firstOrNull { it !in baselinePaths }?.let { return it }
        }
        return null
    }

    private fun writeInstalledMarkerFiles(installFiles: List<String>, gamePath: String) {
        installFiles.forEach { fileRef ->
            resolveLocalInstallFile(fileRef)?.parentFile?.let { parentDir ->
                runCatching {
                    File(parentDir, RPCSX_INSTALLED_MARKER_FILE).writeText(gamePath)
                    File(parentDir, RPCSX_INSTALLED_MARKER_FILE_HIDDEN).writeText(gamePath)
                }
            }
        }
    }

    private fun resolveLocalInstallFile(fileRef: String): File? {
        val normalizedRef = fileRef.trim()
        if (normalizedRef.isEmpty() || normalizedRef.startsWith("content://")) {
            return null
        }

        return if (normalizedRef.startsWith("file://")) {
            Uri.parse(normalizedRef).path?.let(::File)
        } else {
            File(normalizedRef)
        }?.takeIf(File::exists)
    }

    private fun maybeExtractBundledRaps() {
        if (!StoragePermission.isGranted(this) || RPCSX.rootDirectory.isBlank()) {
            return
        }

        extractBundledRapsIfNeeded()
    }

    private fun extractBundledRapsIfNeeded() {
        val targetUserDir = File(RPCSX.rootDirectory)
            .resolve("config/dev_hdd0/home")
            .resolve(BUNDLED_RAPS_TARGET_USER)
        val markerFile = targetUserDir.resolve(BUNDLED_RAPS_MARKER_FILE)

        if (markerFile.exists()) {
            return
        }

        targetUserDir.mkdirs()

        assets.open(BUNDLED_RAPS_ASSET).use { assetStream ->
            ZipInputStream(assetStream).use { zipStream ->
                while (true) {
                    val entry = zipStream.nextEntry ?: break
                    val normalizedEntryName = entry.name.substringAfter('/', entry.name).trimStart('/')
                    if (normalizedEntryName.isEmpty()) {
                        zipStream.closeEntry()
                        continue
                    }

                    val destination = File(targetUserDir, normalizedEntryName)
                    val canonicalTargetDir = targetUserDir.canonicalFile
                    val canonicalDestination = destination.canonicalFile
                    if (!canonicalDestination.path.startsWith(canonicalTargetDir.path + File.separator)) {
                        zipStream.closeEntry()
                        continue
                    }

                    if (entry.isDirectory) {
                        canonicalDestination.mkdirs()
                        zipStream.closeEntry()
                        continue
                    }

                    canonicalDestination.parentFile?.mkdirs()
                    BufferedOutputStream(canonicalDestination.outputStream()).use { output ->
                        zipStream.copyTo(output)
                    }
                    zipStream.closeEntry()
                }
            }
        }

        markerFile.writeText(BUNDLED_RAPS_ASSET)
    }
}
