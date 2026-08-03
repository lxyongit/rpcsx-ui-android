package net.rpcsx

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.annotation.Keep
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File


enum class FirmwareStatus {
    None,
    Installed,
    Compiled
}

@Serializable
private data class FirmwareInfo(val version: String?, val status: FirmwareStatus)

class FirmwareRepository {
    companion object {
        val progressChannel: MutableState<Long?> = mutableStateOf(null)
        val preparing: MutableState<Boolean> = mutableStateOf(false)
        val preparingProgressValue: MutableState<Long> = mutableStateOf(0L)
        val preparingProgressMax: MutableState<Long> = mutableStateOf(0L)
        val version: MutableState<String?> = mutableStateOf(null)
        val status: MutableState<FirmwareStatus> = mutableStateOf(FirmwareStatus.None)

        fun save() {
                try {
                    File(RPCSX.rootDirectory + "fw.json").writeText(
                        Json.encodeToString(
                            FirmwareInfo(version.value, status.value)
                        )
                    )
                } catch (e: Exception) {
                    e.printStackTrace()

            }
        }

        fun load() {
                try {
                    val firmwareFile = File(RPCSX.rootDirectory + "fw.json")
                    if (!firmwareFile.isFile) {
                        return
                    }

                    val info = Json.decodeFromString<FirmwareInfo>(firmwareFile.readText())
                    status.value = info.status
                    version.value = info.version
                } catch (e: Exception) {
                    e.printStackTrace()
                }
        }

        @Keep
        @JvmStatic
        fun onFirmwareInstalled(version: String?) {
            updateStatus(version, FirmwareStatus.Installed)
        }

        @Keep
        @JvmStatic
        fun onFirmwareCompiled(version: String?) {
            updateStatus(version, FirmwareStatus.Compiled)
        }

        fun updateStatus(version: String?, status: FirmwareStatus) {
            synchronized(Companion.version) {
                Companion.version.value = version
                Companion.status.value = status

                save()
            }
        }
    }
}
