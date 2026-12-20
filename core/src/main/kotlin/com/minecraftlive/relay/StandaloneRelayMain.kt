package com.minecraftlive.relay

import com.minecraftlive.protocol.CloseReasonCode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class StandaloneCliResult(
    val showHelp: Boolean = false,
    val error: String? = null,
    val config: RelayServerConfig = RelayServerConfig(allowMultiRoom = true),
)

fun parseCliArgs(args: Array<String>): StandaloneCliResult {
    var bindAddress = "0.0.0.0"
    var port = 25580
    var maxViewers = 16
    var tickRate = 20
    var passcode = ""
    var hostToken = ""
    var allowMultiRoom = true
    var chatEnabled = true

    var i = 0
    while (i < args.size) {
        val arg = args[i]
        when (arg) {
            "-h", "--help" -> return StandaloneCliResult(showHelp = true)
            "--single-room" -> allowMultiRoom = false
            "--disable-chat" -> chatEnabled = false
            "--bind" -> {
                val value = args.getOrNull(++i) ?: return StandaloneCliResult(error = "Missing value for --bind")
                bindAddress = value.trim().ifEmpty { "0.0.0.0" }
            }
            "--port" -> {
                val raw = args.getOrNull(++i) ?: return StandaloneCliResult(error = "Missing value for --port")
                val parsed = raw.toIntOrNull()
                    ?: return StandaloneCliResult(error = "Invalid integer for --port: $raw")
                if (parsed < 0 || parsed > 65535) {
                    return StandaloneCliResult(error = "Port out of range (0..65535): $parsed")
                }
                port = parsed
            }
            "--max-viewers" -> {
                val raw = args.getOrNull(++i) ?: return StandaloneCliResult(error = "Missing value for --max-viewers")
                val parsed = raw.toIntOrNull()
                    ?: return StandaloneCliResult(error = "Invalid integer for --max-viewers: $raw")
                maxViewers = parsed.coerceIn(1, 32)
            }
            "--tick-rate" -> {
                val raw = args.getOrNull(++i) ?: return StandaloneCliResult(error = "Missing value for --tick-rate")
                val parsed = raw.toIntOrNull()
                    ?: return StandaloneCliResult(error = "Invalid integer for --tick-rate: $raw")
                tickRate = parsed.coerceIn(5, 20)
            }
            "--passcode" -> {
                passcode = args.getOrNull(++i) ?: return StandaloneCliResult(error = "Missing value for --passcode")
            }
            "--host-token" -> {
                hostToken = args.getOrNull(++i) ?: return StandaloneCliResult(error = "Missing value for --host-token")
            }
            else -> return StandaloneCliResult(error = "Unknown argument: $arg")
        }
        i++
    }

    return StandaloneCliResult(
        config = RelayServerConfig(
            bindAddress = bindAddress,
            port = port,
            defaultMaxViewers = maxViewers,
            defaultTickRate = tickRate,
            defaultPasscode = passcode,
            requiredHostToken = hostToken,
            allowMultiRoom = allowMultiRoom,
            defaultChatEnabled = chatEnabled,
        )
    )
}

fun usageText(): String = """
MinecraftLive Standalone Cloud Relay Server (v1.0.0 · Multi-Version MC 1.16.5 - 1.21.11)
Usage: java -jar minecraftlive-relay-1.0.0.jar [options]

Options:
  --bind <addr>         Bind address (default: 0.0.0.0)
  --port <port>         Listen port, 0 for auto (default: 25580)
  --max-viewers <n>     Max viewers per room, 1..32 (default: 16)
  --tick-rate <hz>      Relay broadcast tick rate, 5..20 (default: 20)
  --passcode <text>     Default room passcode for viewers (default: none)
  --host-token <token>  Required host auth token (default: none)
  --single-room         Disable multi-room routing (single 'default' room)
  --disable-chat        Disable viewer chat by default
  -h, --help            Print this help message and exit
""".trimIndent()

fun main(args: Array<String>) {
    val parsed = parseCliArgs(args)
    if (parsed.showHelp) {
        println(usageText())
        return
    }
    if (parsed.error != null) {
        System.err.println("Error: ${parsed.error}")
        System.err.println()
        System.err.println(usageText())
        kotlin.system.exitProcess(2)
    }

    val server = RelayRoomServer(parsed.config)
    val shutdownLatch = CountDownLatch(1)
    val statsExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "minecraftlive-relay-stats").apply { isDaemon = true }
    }

    Runtime.getRuntime().addShutdownHook(Thread({
        println("[MinecraftLive-Relay] Shutting down...")
        statsExecutor.shutdownNow()
        server.stop(CloseReasonCode.SERVER_SHUTDOWN, "Relay server shutdown")
        shutdownLatch.countDown()
    }, "minecraftlive-relay-shutdown"))

    server.start()
    println(
        "[MinecraftLive-Relay] Listening on ${parsed.config.bindAddress}:${server.boundPort()} " +
            "(multiRoom=${parsed.config.allowMultiRoom}, maxViewers=${parsed.config.defaultMaxViewers}, " +
            "tickRate=${parsed.config.defaultTickRate}Hz, chatEnabled=${parsed.config.defaultChatEnabled}, " +
            "hostTokenRequired=${parsed.config.requiredHostToken.isNotEmpty()})"
    )

    statsExecutor.scheduleAtFixedRate({
        if (server.isRunning()) {
            println(
                "[MinecraftLive-Relay] activeRooms=${server.activeRoomCount()} " +
                    "totalViewers=${server.totalViewerCount()}"
            )
        }
    }, 30L, 30L, TimeUnit.SECONDS)

    shutdownLatch.await()
}
