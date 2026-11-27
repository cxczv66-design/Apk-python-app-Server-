package com.example.services

import androidx.annotation.Keep
import com.example.IShellService
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

@Keep
class ShizukuShellService : IShellService.Stub() {

    override fun executeCommand(command: String?): String {
        val cmd = command?.trim().orEmpty()
        if (cmd.isEmpty()) {
            return "EXIT:-1\nEmpty command"
        }

        return try {
            val process = ProcessBuilder("sh", "-c", cmd)
                .redirectErrorStream(true)
                .start()

            val output = BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                reader.readText()
            }

            val finished = process.waitFor(15, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                "EXIT:-2\nCommand timed out after 15s\n$output"
            } else {
                val exitCode = process.exitValue()
                "EXIT:$exitCode\n${output.trim()}"
            }
        } catch (e: Exception) {
            "EXIT:-1\nException: ${e.message ?: e::class.java.simpleName}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }
}
