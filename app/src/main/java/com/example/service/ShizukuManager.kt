package com.example.service

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.example.BuildConfig
import com.example.IShellService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

data class ShizukuState(
    val isBinderAlive: Boolean = false,
    val isPermissionGranted: Boolean = false,
    val isUserServiceBound: Boolean = false,
    val statusDetail: String = "Disconnected"
) {
    val isReady: Boolean
        get() = isBinderAlive && isPermissionGranted
}

data class ShizukuCommandResult(
    val success: Boolean,
    val exitCode: Int,
    val output: String
)

class ShizukuManager(private val context: Context) {

    private val appContext = context.applicationContext

    // Dedicated scope decoupled from ViewModel/UI lifecycle so privileged commands complete reliably
    private val shizukuScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _state = MutableStateFlow(ShizukuState())
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    @Volatile
    private var shellService: IShellService? = null

    @Volatile
    private var initialized = false

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, ShizukuShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("hive_shell")
            .debuggable(BuildConfig.DEBUG)
            .version(1)
    }

    private val userServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shellService = IShellService.Stub.asInterface(service)
            _state.update {
                it.copy(
                    isUserServiceBound = shellService != null,
                    statusDetail = "UserService Active"
                )
            }
            TelemetryBus.logInfo("SHIZUKU", "Privileged UserService bound and ready")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            _state.update {
                it.copy(
                    isUserServiceBound = false,
                    statusDetail = if (it.isReady) "Permission Granted (Rebinding)" else "Disconnected"
                )
            }
            TelemetryBus.logWarn("SHIZUKU", "UserService disconnected")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        TelemetryBus.logInfo("SHIZUKU", "Shizuku binder received")
        refreshStatusAndBind()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        _state.value = ShizukuState(
            isBinderAlive = false,
            isPermissionGranted = false,
            isUserServiceBound = false,
            statusDetail = "Binder Dead"
        )
        TelemetryBus.logWarn("SHIZUKU", "Shizuku binder died")
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE_SHIZUKU) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    TelemetryBus.logInfo("SHIZUKU", "Shizuku permission granted")
                    refreshStatusAndBind()
                } else {
                    TelemetryBus.logWarn("SHIZUKU", "Shizuku permission denied by user")
                    _state.update {
                        it.copy(
                            isPermissionGranted = false,
                            statusDetail = "Permission Denied"
                        )
                    }
                }
            }
        }

    fun initialize() {
        if (initialized) {
            refreshStatusAndBind()
            return
        }
        initialized = true
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
            refreshStatusAndBind()
        } catch (e: Exception) {
            TelemetryBus.logError("SHIZUKU", "Initialization error: ${e.message}")
        }
    }

    fun refreshStatusAndBind() {
        try {
            val alive = Shizuku.pingBinder()
            if (!alive) {
                _state.value = ShizukuState(
                    isBinderAlive = false,
                    isPermissionGranted = false,
                    isUserServiceBound = false,
                    statusDetail = "Shizuku Not Running"
                )
                return
            }

            if (Shizuku.isPreV11()) {
                _state.value = ShizukuState(
                    isBinderAlive = true,
                    isPermissionGranted = false,
                    isUserServiceBound = false,
                    statusDetail = "Shizuku < v11 Unsupported"
                )
                return
            }

            val granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            _state.update {
                it.copy(
                    isBinderAlive = true,
                    isPermissionGranted = granted,
                    isUserServiceBound = shellService != null,
                    statusDetail = when {
                        !granted -> "Awaiting Permission"
                        shellService != null -> "UserService Active"
                        else -> "Binding Shell Service"
                    }
                )
            }

            if (granted && shellService == null) {
                bindUserService()
            }
        } catch (e: Exception) {
            TelemetryBus.logError("SHIZUKU", "Status check failed: ${e.message}")
        }
    }

    fun requestPermission() {
        try {
            if (!Shizuku.pingBinder()) {
                TelemetryBus.logWarn("SHIZUKU", "Cannot request permission: Shizuku service is not running")
                refreshStatusAndBind()
                return
            }
            if (Shizuku.isPreV11()) {
                TelemetryBus.logWarn("SHIZUKU", "Shizuku version is older than v11")
                return
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                refreshStatusAndBind()
                return
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                TelemetryBus.logWarn("SHIZUKU", "Grant permission inside the Shizuku manager app")
            }
            TelemetryBus.logInfo("SHIZUKU", "Requesting Shizuku permission…")
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
        } catch (e: Exception) {
            TelemetryBus.logError("SHIZUKU", "Permission request failed: ${e.message}")
        }
    }

    private fun bindUserService() {
        try {
            Shizuku.bindUserService(userServiceArgs, userServiceConnection)
        } catch (e: Exception) {
            TelemetryBus.logError("SHIZUKU", "Failed to bind UserService: ${e.message}")
        }
    }

    suspend fun executeCommand(command: String): ShizukuCommandResult {
        val cleanCmd = command.trim()
        if (cleanCmd.isEmpty()) {
            return ShizukuCommandResult(false, -1, "Empty command")
        }

        // Always log the exact command before execution
        TelemetryBus.logAction("SHIZUKU", "Dispatching command: $cleanCmd")

        val deferred = shizukuScope.async {
            withTimeout(COMMAND_TIMEOUT_MS) {
                if (!Shizuku.pingBinder()) {
                    val msg = "Shizuku binder is not alive (pingBinder=false). Start Shizuku service first."
                    TelemetryBus.logError("SHIZUKU", msg)
                    return@withTimeout ShizukuCommandResult(false, -1, msg)
                }

                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    val msg = "Shizuku permission not granted."
                    TelemetryBus.logError("SHIZUKU", msg)
                    return@withTimeout ShizukuCommandResult(false, -1, msg)
                }

                if (shellService == null) {
                    bindUserService()
                    withTimeoutOrNull(USER_SERVICE_BIND_TIMEOUT_MS) {
                        while (shellService == null) {
                            delay(BIND_POLL_INTERVAL_MS)
                        }
                    }
                }

                val service = shellService
                if (service != null) {
                    TelemetryBus.logAction("SHIZUKU", "exec[UserService]> $cleanCmd")
                    val raw = service.executeCommand(cleanCmd)
                    val firstLine = raw.substringBefore('\n')
                    val exitCode = firstLine.removePrefix("EXIT:").toIntOrNull() ?: -1
                    val body = raw.substringAfter('\n', "")
                    val success = exitCode == 0
                    if (success) {
                        TelemetryBus.logInfo(
                            "SHIZUKU",
                            "exit=0 ${body.take(150).ifEmpty { "(ok)" }}"
                        )
                    } else {
                        TelemetryBus.logError("SHIZUKU", "exit=$exitCode $body")
                    }
                    return@withTimeout ShizukuCommandResult(success, exitCode, body)
                }

                executeViaLegacyProcess(cleanCmd)
            }
        }

        return try {
            deferred.await()
        } catch (e: TimeoutCancellationException) {
            val msg = "Shizuku command timed out after ${COMMAND_TIMEOUT_MS}ms: $cleanCmd"
            TelemetryBus.logWarn("SHIZUKU", msg)
            ShizukuCommandResult(false, -2, msg)
        } catch (e: CancellationException) {
            TelemetryBus.logWarn(
                "SHIZUKU",
                "Caller awaited cancellation for command '$cleanCmd' (running detached): ${e.message}"
            )
            ShizukuCommandResult(false, -3, "Command waiter cancelled: ${e.message ?: "cancelled"}")
        } catch (e: Exception) {
            val err = "Shizuku command exception: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("SHIZUKU", err)
            ShizukuCommandResult(false, -1, err)
        }
    }

    suspend fun executeCommandBatch(
        commands: List<String>,
        interCommandDelayMs: Long = 0L
    ): List<ShizukuCommandResult> {
        if (commands.isEmpty()) return emptyList()
        val results = mutableListOf<ShizukuCommandResult>()
        for ((index, cmd) in commands.withIndex()) {
            val res = executeCommand(cmd)
            results.add(res)
            if (interCommandDelayMs > 0L && index < commands.lastIndex) {
                delay(interCommandDelayMs)
            }
        }
        return results
    }

    private fun executeViaLegacyProcess(command: String): ShizukuCommandResult {
        return try {
            if (!Shizuku.pingBinder()) {
                val msg = "Shizuku binder lost before Shizuku.newProcess execution."
                TelemetryBus.logError("SHIZUKU", msg)
                return ShizukuCommandResult(false, -1, msg)
            }

            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }

            TelemetryBus.logAction("SHIZUKU", "exec[newProcess]> $command")
            val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            val stdout = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val stderr = BufferedReader(InputStreamReader(process.errorStream)).use { it.readText() }
            val code = process.waitFor()
            val combined = listOf(stdout.trim(), stderr.trim())
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (code == 0) {
                TelemetryBus.logInfo("SHIZUKU", "newProcess exit=0 ${combined.take(150)}")
            } else {
                TelemetryBus.logError("SHIZUKU", "newProcess exit=$code $combined")
            }
            ShizukuCommandResult(code == 0, code, combined)
        } catch (e: Exception) {
            val err = "UserService unavailable and Shizuku.newProcess failed: ${e.message}"
            TelemetryBus.logError("SHIZUKU", err)
            ShizukuCommandResult(false, -1, err)
        }
    }

    fun release() {
        try {
            if (initialized) {
                Shizuku.removeBinderReceivedListener(binderReceivedListener)
                Shizuku.removeBinderDeadListener(binderDeadListener)
                Shizuku.removeRequestPermissionResultListener(permissionResultListener)
                if (shellService != null) {
                    Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
                }
                initialized = false
            }
        } catch (e: Exception) {
            TelemetryBus.logWarn("SHIZUKU", "Release warning: ${e.message}")
        }
    }

    companion object {
        private const val REQUEST_CODE_SHIZUKU = 1001
        private const val USER_SERVICE_BIND_TIMEOUT_MS = 10_000L
        private const val COMMAND_TIMEOUT_MS = 15_000L
        private const val BIND_POLL_INTERVAL_MS = 50L
    }
}
