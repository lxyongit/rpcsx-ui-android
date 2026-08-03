package net.rpcsx.ui.settings.main

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.launch
import net.rpcsx.R
import net.rpcsx.RPCSX
import net.rpcsx.UserRepository
import net.rpcsx.dialogs.AlertDialogQueue
import net.rpcsx.provider.AppDataDocumentProvider
import net.rpcsx.ui.common.ComposePreview
import net.rpcsx.ui.settings.components.core.PreferenceIcon
import net.rpcsx.ui.settings.components.preference.HomePreference
import net.rpcsx.utils.FileUtil
import net.rpcsx.utils.RpcsxUpdater
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    navigateBack: () -> Unit,
    navigateTo: (path: String) -> Unit,
    onRefresh: () -> Unit
) {
    val topBarScrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val activeUser by remember { UserRepository.activeUser }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var isCheckingRpcsxUpdate by remember { mutableStateOf(false) }
    var isUpdatingRpcsx by remember { mutableStateOf(false) }
    var rpcsxUpdateVersion by remember { mutableStateOf<String?>(null) }
    var rpcsxUpdateProgressValue by remember { mutableLongStateOf(0L) }
    var rpcsxUpdateProgressMax by remember { mutableLongStateOf(0L) }

    Scaffold(
        modifier = Modifier
            .nestedScroll(topBarScrollBehavior.nestedScrollConnection)
            .then(modifier), topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings),
                        fontWeight = FontWeight.Medium
                    )
                },
                scrollBehavior = topBarScrollBehavior,
                navigationIcon = {
                    IconButton(
                        onClick = navigateBack
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_keyboard_arrow_left),
                            null
                        )
                    }
                })
        }
    ) { contentPadding ->
        val configPicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
            onResult = { uri: Uri? ->
                uri?.let {
                    if (FileUtil.importConfig(context, it))
                        onRefresh()
                }
            }
        )

        val configExporter = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/x-yaml"),
            onResult = { uri: Uri? ->
                uri?.let { FileUtil.exportConfig(context, it) }
            }
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            item {
                Spacer(modifier = Modifier.height(16.dp))
            }

            item(
                key = "internal_directory"
            ) {
                HomePreference(
                    title = stringResource(R.string.view_internal_dir),
                    icon = { PreferenceIcon(icon = painterResource(R.drawable.ic_folder)) },
                    description = stringResource(R.string.view_internal_dir_description),
                    onClick = {
                        if (!FileUtil.launchInternalDir(context)) {
                            AlertDialogQueue.showDialog(
                                R.string.failed_to_view_internal_dir,
                                R.string.no_activity_to_handle_action
                            )
                        }
                    }
                )
            }

            item(
                key = "users"
            ) {
                HomePreference(
                    title = stringResource(R.string.users),
                    description = "${stringResource(R.string.active_user)}: ${
                        UserRepository.getUsername(
                            activeUser
                        )
                    }",
                    icon = {
                        PreferenceIcon(icon = painterResource(id = R.drawable.ic_person))
                    },
                    onClick = {
                        navigateTo("users")
                    }
                )
            }

            item(key = "update_channels") {
                HomePreference(
                    title = stringResource(R.string.download_channels),
                    icon = { PreferenceIcon(icon = painterResource(R.drawable.ic_cloud_download)) },
                    description = "",
                    onClick = {
                        navigateTo("update_channels")
                    }
                )
            }

            item(key = "check_rpcsx_update") {
                HomePreference(
                    title = stringResource(R.string.check_rpcsx_update),
                    icon = { PreferenceIcon(icon = painterResource(R.drawable.ic_cloud_download)) },
                    description = stringResource(
                        R.string.check_rpcsx_update_description,
                        RpcsxUpdater.getCurrentVersion() ?: stringResource(R.string.none)
                    ),
                    onClick = {
                        if (isCheckingRpcsxUpdate || isUpdatingRpcsx) {
                            return@HomePreference
                        }

                        isCheckingRpcsxUpdate = true
                        coroutineScope.launch {
                            val updateVersion = RpcsxUpdater.checkForUpdate()
                            isCheckingRpcsxUpdate = false

                            if (updateVersion == null) {
                                AlertDialogQueue.showDialog(
                                    title = context.getString(R.string.check_rpcsx_update),
                                    message = context.getString(R.string.no_rpcsx_update_available)
                                )
                            } else {
                                rpcsxUpdateVersion = updateVersion
                            }
                        }
                    }
                )
            }

            item(key = "advanced_settings") {
                HomePreference(
                    title = stringResource(R.string.advanced_settings),
                    icon = { Icon(painterResource(R.drawable.tune), null) },
                    description = stringResource(R.string.advanced_settings_description),
                    onClick = {
                        navigateTo("settings@@$")
                    },
                    onLongClick = {
                        AlertDialogQueue.showDialog(
                            titleRes = R.string.manage_settings,
                            confirmTextRes = R.string.export,
                            dismissTextRes = R.string.import_,
                            onDismiss = {
                                configPicker.launch(arrayOf("*/*"))
                            },
                            onConfirm = {
                                configExporter.launch("config.yml")
                            }
                        )
                    }
                )
            }

            item(
                key = "custom_driver"
            ) {
                HomePreference(
                    title = stringResource(R.string.custom_driver),
                    icon = { Icon(painterResource(R.drawable.memory), contentDescription = null) },
                    description = stringResource(R.string.custom_driver_description),
                    onClick = {
                        if (RPCSX.instance.supportsCustomDriverLoading()) {
                            navigateTo("drivers")
                        } else {
                            AlertDialogQueue.showDialog(
                                titleRes = R.string.custom_driver_not_supported,
                                messageRes = R.string.custom_driver_not_supported_description,
                                confirmTextRes = R.string.close,
                                dismissTextRes = null
                            )
                        }
                    }
                )
            }

            item(key = "controls") {
                HomePreference(
                    title = stringResource(R.string.controls),
                    icon = { Icon(painterResource(R.drawable.gamepad), null) },
                    description = stringResource(R.string.controls_description),
                    onClick = { navigateTo("controls") }
                )
            }

            item(key = "share_logs") {
                HomePreference(
                    title = stringResource(R.string.share_log),
                    icon = {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_share),
                            contentDescription = null
                        )
                    },
                    description = stringResource(R.string.share_log_description),
                    onClick = {
                        val file = DocumentFile.fromSingleUri(
                            context, DocumentsContract.buildDocumentUri(
                                AppDataDocumentProvider.AUTHORITY,
                                "${AppDataDocumentProvider.ROOT_ID}/cache/RPCSX${if (RPCSX.lastPlayedGame.isNotEmpty()) "" else ".old"}.log"
                            )
                        )

                        if (file != null && file.exists() && file.length() != 0L) {
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                setDataAndType(file.uri, "text/plain")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                putExtra(Intent.EXTRA_STREAM, file.uri)
                            }
                            context.startActivity(
                                Intent.createChooser(
                                    intent,
                                    context.getString(R.string.share_log)
                                )
                            )
                        } else {
                            Toast.makeText(
                                context,
                                R.string.log_not_found,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            }
        }

        if (isCheckingRpcsxUpdate) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text(stringResource(R.string.check_rpcsx_update)) },
                text = { Text(stringResource(R.string.checking_rpcsx_update)) },
                confirmButton = {}
            )
        }

        if (rpcsxUpdateVersion != null) {
            val startUpdate = {
                isUpdatingRpcsx = true
                rpcsxUpdateProgressValue = 0L
                rpcsxUpdateProgressMax = 0L

                coroutineScope.launch {
                    val file = RpcsxUpdater.downloadUpdate(
                        File(context.filesDir.canonicalPath)
                    ) { value, max ->
                        rpcsxUpdateProgressValue = value
                        rpcsxUpdateProgressMax = max
                    }

                    isUpdatingRpcsx = false

                    if (file != null) {
                        RpcsxUpdater.installUpdate(context, file)
                    }

                    rpcsxUpdateVersion = null
                }

                Unit
            }

            AlertDialog(
                onDismissRequest = {
                    if (!isUpdatingRpcsx) {
                        rpcsxUpdateVersion = null
                    }
                },
                title = {
                    Text(
                        if (isUpdatingRpcsx) {
                            stringResource(R.string.downloading_rpcsx, rpcsxUpdateVersion!!)
                        } else {
                            stringResource(R.string.rpcsx_update_available)
                        }
                    )
                },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (isUpdatingRpcsx) {
                            if (rpcsxUpdateProgressMax == 0L) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(
                                    progress = { rpcsxUpdateProgressValue / rpcsxUpdateProgressMax.toFloat() },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                stringResource(
                                    R.string.current_and_new_version,
                                    RpcsxUpdater.getCurrentVersion() ?: stringResource(R.string.none),
                                    rpcsxUpdateVersion!!
                                )
                            )
                        }
                    }
                },
                confirmButton = {
                    if (!isUpdatingRpcsx) {
                        TextButton(onClick = startUpdate) {
                            Text(stringResource(R.string.update))
                        }
                    }
                },
                dismissButton = {
                    if (!isUpdatingRpcsx) {
                        TextButton(onClick = { rpcsxUpdateVersion = null }) {
                            Text(stringResource(R.string.close))
                        }
                    }
                }
            )
        }
    }
}

@Preview
@Composable
private fun SettingsScreenPreview() {
    ComposePreview {
//        SettingsScreen {}
    }
}
