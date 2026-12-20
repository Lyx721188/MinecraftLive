package com.minecraftlive.relay

import com.minecraftlive.host.HostRelayClient
import com.minecraftlive.protocol.AdminAction
import com.minecraftlive.protocol.BlockDiff
import com.minecraftlive.protocol.BlockEntitySync
import com.minecraftlive.protocol.CameraMode
import com.minecraftlive.protocol.CameraState
import com.minecraftlive.protocol.ChunkColumnData
import com.minecraftlive.protocol.ChunkSectionCodec
import com.minecraftlive.protocol.ChunkSectionData
import com.minecraftlive.protocol.CloseReasonCode
import com.minecraftlive.protocol.DEFAULT_ROOM_CODE
import com.minecraftlive.protocol.EntitySync
import com.minecraftlive.protocol.ErrorCode
import com.minecraftlive.protocol.HostAdminCommand
import com.minecraftlive.protocol.HostSnapshot
import com.minecraftlive.protocol.PlayerSkinData
import com.minecraftlive.protocol.ProtocolCodec
import com.minecraftlive.protocol.ViewerControl
import com.minecraftlive.protocol.ViewerIntent
import com.minecraftlive.protocol.WorldEnvironment
import com.minecraftlive.viewer.ViewerRelayClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.util.UUID

class RelayIntegrationTest {
    private fun findFreePort(): Int {
        ServerSocket(0).use { socket ->
            return socket.localPort
        }
    }

    private fun awaitCondition(timeoutMs: Long = 3000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(25)
        }
        return condition()
    }

    private fun simpleSnapshot(
        dimension: String = "minecraft:overworld",
        chunkX: Int = 0,
        chunkZ: Int = 0,
        blockStateId: Int = 101,
        seq: Long = 1L,
        hostUuid: UUID = UUID.randomUUID(),
    ): HostSnapshot {
        val chunk0 = ChunkMath.pack(chunkX, chunkZ)
        val pos = ChunkMath.packBlockPos((chunkX shl 4) + 4, 64, (chunkZ shl 4) + 4)
        return HostSnapshot(
            dimensionKey = dimension,
            loadedChunkSet = longArrayOf(chunk0),
            chunkColumns = emptyList(),
            blockDiffs = listOf(BlockDiff(pos, blockStateId)),
            blockEntities = emptyList(),
            blockEvents = emptyList(),
            entityDiffs = listOf(
                EntitySync(hostUuid, "minecraft:player", 4.0, 64.0, 4.0, 0f, 0f, 0f, 0f, 0f, 0f, 0, 1, "Host", emptyList())
            ),
            playerSkins = emptyList(),
            sounds = emptyList(),
            particles = emptyList(),
            environment = WorldEnvironment(10L, 6000L, 0f, 0f),
            playerCamera = CameraState(dimension, 4.0, 64.0, 4.0, 0f, 0f),
            sequence = seq,
        )
    }

    @Test
    fun `late joining viewer receives full cached state and reposition works`() {
        val port = findFreePort()
        val server = RelayRoomServer("127.0.0.1", port, 5, 20)
        val hostClient = HostRelayClient("127.0.0.1", port, "Host", DEFAULT_ROOM_CODE, "", "", 5, 20)
        var viewerClient: ViewerRelayClient? = null

        try {
            server.start()
            hostClient.connect()
            assertTrue(awaitCondition { server.activeRoomCount() == 1 })

            val chunk0 = ChunkMath.pack(0, 0)
            val block1 = ChunkMath.packBlockPos(4, 64, 4)
            val block2 = ChunkMath.packBlockPos(8, 65, 8)
            val hostEntityUuid = UUID.randomUUID()

            hostClient.sendSnapshot(
                HostSnapshot(
                    dimensionKey = "minecraft:overworld",
                    loadedChunkSet = longArrayOf(chunk0),
                    chunkColumns = emptyList(),
                    blockDiffs = listOf(BlockDiff(block1, 101)),
                    blockEntities = listOf(BlockEntitySync(block1, "minecraft:sign", byteArrayOf(1, 2, 3))),
                    blockEvents = emptyList(),
                    entityDiffs = emptyList(),
                    playerSkins = listOf(PlayerSkinData(hostEntityUuid, "Host", "texVal", "texSig")),
                    sounds = emptyList(),
                    particles = emptyList(),
                    environment = WorldEnvironment(),
                    playerCamera = CameraState("minecraft:overworld", 4.0, 64.0, 4.0, 0f, 0f),
                    sequence = 1L,
                )
            )
            hostClient.sendSnapshot(
                HostSnapshot(
                    dimensionKey = "minecraft:overworld",
                    loadedChunkSet = longArrayOf(chunk0),
                    chunkColumns = emptyList(),
                    blockDiffs = listOf(BlockDiff(block2, 202)),
                    blockEntities = emptyList(),
                    blockEvents = emptyList(),
                    entityDiffs = listOf(
                        EntitySync(hostEntityUuid, "minecraft:player", 8.0, 65.0, 8.0, 0f, 0f, 0f, 90f, 0f, 90f, 0, 1, "Host", emptyList())
                    ),
                    playerSkins = emptyList(),
                    sounds = emptyList(),
                    particles = emptyList(),
                    environment = WorldEnvironment(),
                    playerCamera = CameraState("minecraft:overworld", 8.0, 65.0, 8.0, 90f, 0f),
                    sequence = 2L,
                )
            )

            assertTrue(awaitCondition { server.loadedChunkCount() == 1 })

            viewerClient = ViewerRelayClient("127.0.0.1", port, "Bob", DEFAULT_ROOM_CODE, "")
            viewerClient.connect()
            assertTrue(viewerClient.isConnected)

            var receivedSnapshot: HostSnapshot? = null
            assertTrue(awaitCondition {
                receivedSnapshot = viewerClient.consumeSnapshot()
                receivedSnapshot != null
            }, "Late-joining viewer must receive bootstrap snapshot")

            val blockMap = receivedSnapshot!!.blockDiffs.associate { it.blockPos to it.blockStateId }
            assertEquals(101, blockMap[block1])
            assertEquals(202, blockMap[block2])
            assertEquals(1, receivedSnapshot!!.blockEntities.size)
            assertEquals(1, receivedSnapshot!!.playerSkins.size)
            assertEquals(1, receivedSnapshot!!.entityDiffs.size)

            assertNull(viewerClient.consumePendingReposition())

            viewerClient.sendControl(
                ViewerControl(ViewerIntent.HEARTBEAT, CameraMode.FREE_SPECTATOR, 500.0, 70.0, 500.0)
            )

            var reposition = viewerClient.consumePendingReposition()
            assertTrue(awaitCondition {
                reposition = viewerClient.consumePendingReposition()
                reposition != null
            }, "Out-of-range viewer should be repositioned")
            assertEquals(8.0, reposition!!.x)
            assertEquals(8.0, reposition!!.z)
            assertEquals(ErrorCode.OUT_OF_RANGE_REPOSITION, reposition!!.reasonCode)
        } finally {
            viewerClient?.close()
            hostClient.close()
            server.stop(CloseReasonCode.HOST_CLOSED)
        }
    }

    @Test
    fun `transfers large multi-hundred-kilobyte compressed snapshot intact across netty pipeline`() {
        val port = findFreePort()
        val server = RelayRoomServer("127.0.0.1", port, 5, 20)
        val hostClient = HostRelayClient("127.0.0.1", port, "Host", DEFAULT_ROOM_CODE, "", "", 5, 20)
        val viewerClient = ViewerRelayClient("127.0.0.1", port, "ViewerLarge", DEFAULT_ROOM_CODE, "")

        try {
            server.start()
            hostClient.connect()
            assertTrue(awaitCondition { server.activeRoomCount() == 1 })
            viewerClient.connect()
            assertTrue(awaitCondition { viewerClient.roomState()?.viewerCount == 1 })

            // Build 8 chunk columns with 4 sections each containing alternating blocks (>300KB uncompressed)
            val columns = ArrayList<ChunkColumnData>()
            val loaded = LongArray(8)
            for (c in 0 until 8) {
                val chunkPos = ChunkMath.pack(c, 0)
                loaded[c] = chunkPos
                val sections = ArrayList<ChunkSectionData>()
                for (sy in 0 until 4) {
                    val blocks = IntArray(ChunkSectionCodec.SECTION_BLOCK_COUNT) { idx ->
                        ((c * 7 + sy * 13 + idx) % 19) + 1
                    }
                    sections.add(ChunkSectionCodec.encodeBlockStates(sy, blocks, listOf("minecraft:plains"), ByteArray(0)))
                }
                columns.add(ChunkColumnData(chunkPos, -4, sections))
            }

            val largeSnapshot = HostSnapshot(
                dimensionKey = "minecraft:overworld",
                loadedChunkSet = loaded,
                chunkColumns = columns,
                blockDiffs = emptyList(),
                blockEntities = emptyList(),
                blockEvents = emptyList(),
                entityDiffs = emptyList(),
                playerSkins = emptyList(),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(),
                playerCamera = CameraState("minecraft:overworld", 0.0, 64.0, 0.0, 0f, 0f),
                sequence = 99L,
            )

            val rawSize = ProtocolCodec.encodeHostSnapshotPayload(largeSnapshot).size
            assertTrue(rawSize > 200_000, "Expected large uncompressed snapshot >200KB, got $rawSize bytes")

            hostClient.sendSnapshot(largeSnapshot)

            var mergedReceived: HostSnapshot? = null
            assertTrue(awaitCondition(5000L) {
                val next = viewerClient.consumeSnapshot()
                if (next != null) {
                    mergedReceived = if (mergedReceived == null) next else RoomMirrorCache.mergeSnapshots(mergedReceived!!, next)
                }
                mergedReceived?.chunkColumns?.size == 8
            }, "Viewer must receive all 8 large chunk columns intact")

            val firstSection = mergedReceived!!.chunkColumns[0].sections[0]
            val decoded = ChunkSectionCodec.decodeBlockStates(firstSection)
            assertEquals(1, decoded[0])
            assertEquals(2, decoded[1])
        } finally {
            viewerClient.close()
            hostClient.close()
            server.stop(CloseReasonCode.HOST_CLOSED)
        }
    }

    @Test
    fun `enforces multi-room isolation auth kick ban and chat controls`() {
        val port = findFreePort()
        val server = RelayRoomServer(
            RelayServerConfig(
                bindAddress = "127.0.0.1",
                port = port,
                defaultMaxViewers = 2,
                defaultTickRate = 20,
                requiredHostToken = "secret-host-key",
                allowMultiRoom = true,
                defaultChatEnabled = true,
            )
        )

        val badTokenHost = HostRelayClient("127.0.0.1", port, "BadHost", "roomA", "", "wrong-token", 2, 20)
        val hostA = HostRelayClient("127.0.0.1", port, "HostA", "roomA", "passA", "secret-host-key", 2, 20)
        val hostB = HostRelayClient("127.0.0.1", port, "HostB", "roomB", "", "secret-host-key", 2, 20)
        val wrongRoomViewer = ViewerRelayClient("127.0.0.1", port, "Lost", "unknownRoom", "")
        val wrongPassViewer = ViewerRelayClient("127.0.0.1", port, "Intruder", "roomA", "wrongPass")
        val viewerA = ViewerRelayClient("127.0.0.1", port, "Alice", "roomA", "passA")
        val viewerB = ViewerRelayClient("127.0.0.1", port, "Bob", "roomB", "")
        var viewerA2: ViewerRelayClient? = null
        var viewerA3Banned: ViewerRelayClient? = null
        var viewerA3Unbanned: ViewerRelayClient? = null

        try {
            server.start()

            // Unauthorized host token rejected
            badTokenHost.connect()
            assertTrue(awaitCondition { badTokenHost.consumeLastError()?.errorCode == ErrorCode.UNAUTHORIZED_HOST })

            hostA.connect()
            hostB.connect()
            assertTrue(awaitCondition { server.activeRoomCount() == 2 })

            hostA.sendSnapshot(simpleSnapshot(blockStateId = 111, seq = 1L))
            hostB.sendSnapshot(simpleSnapshot(dimension = "minecraft:the_nether", blockStateId = 222, seq = 1L))

            // Unknown room & bad passcode rejected
            wrongRoomViewer.connect()
            assertTrue(awaitCondition { wrongRoomViewer.consumeLastError()?.errorCode == ErrorCode.ROOM_NOT_FOUND })

            wrongPassViewer.connect()
            assertTrue(awaitCondition { wrongPassViewer.consumeLastError()?.errorCode == ErrorCode.INVALID_PASSCODE })

            // Valid viewers join separate rooms
            viewerA.connect()
            viewerB.connect()
            assertTrue(awaitCondition { hostA.roomState()?.viewerCount == 1 })
            assertTrue(awaitCondition { hostB.roomState()?.viewerCount == 1 })

            // Room A viewer does not get Room B's Nether snapshot
            var snapA: HostSnapshot? = null
            assertTrue(awaitCondition {
                snapA = viewerA.consumeSnapshot()
                snapA != null
            })
            assertEquals("minecraft:overworld", snapA!!.dimensionKey)

            // Spectator chat works and broadcasts inside roomA only
            viewerA.sendChat("Hi HostA!")
            assertTrue(awaitCondition { hostA.consumeChatMessages().any { it.content == "Hi HostA!" && it.senderName == "Alice" } })
            assertTrue(viewerB.consumeChatMessages().isEmpty())

            // Disable chat via HostAdminCommand -> viewer gets CHAT_DISABLED, host can still chat
            hostA.sendAdminCommand(HostAdminCommand(AdminAction.SET_CHAT_ENABLED, UUID(0L, 0L), false, ""))
            assertTrue(awaitCondition { viewerA.roomState()?.chatEnabled == false })
            Thread.sleep(900) // avoid rate-limit cooldown masking CHAT_DISABLED
            viewerA.sendChat("Should fail")
            assertTrue(awaitCondition { viewerA.consumeLastError()?.errorCode == ErrorCode.CHAT_DISABLED })
            hostA.sendChat("Host announcement")
            assertTrue(awaitCondition { viewerA.consumeChatMessages().any { it.content == "Host announcement" } })

            // Kick viewerA
            val aliceId = hostA.roomState()!!.viewers[0].sessionId
            hostA.sendAdminCommand(HostAdminCommand(AdminAction.KICK_VIEWER, aliceId, false, "AFK"))
            assertTrue(awaitCondition { viewerA.closePayload()?.reasonCode == CloseReasonCode.KICKED_BY_HOST })

            // Ban viewerA2 and verify reconnect blocked until UNBAN_ALL
            viewerA2 = ViewerRelayClient("127.0.0.1", port, "BannedUser", "roomA", "passA")
            viewerA2.connect()
            assertTrue(awaitCondition { hostA.roomState()?.viewers?.any { it.displayName == "BannedUser" } == true })
            val bannedId = hostA.roomState()!!.viewers.first { it.displayName == "BannedUser" }.sessionId
            hostA.sendAdminCommand(HostAdminCommand(AdminAction.BAN_VIEWER, bannedId, false, "Grief"))
            assertTrue(awaitCondition { viewerA2.closePayload()?.reasonCode == CloseReasonCode.BANNED_BY_HOST })

            viewerA3Banned = ViewerRelayClient("127.0.0.1", port, "BannedUser", "roomA", "passA")
            viewerA3Banned.connect()
            assertTrue(awaitCondition { viewerA3Banned.consumeLastError()?.errorCode == ErrorCode.BANNED })
            viewerA3Banned.close()

            hostA.sendAdminCommand(HostAdminCommand(AdminAction.UNBAN_ALL, UUID(0L, 0L), false, ""))
            Thread.sleep(80)
            viewerA3Unbanned = ViewerRelayClient("127.0.0.1", port, "BannedUser", "roomA", "passA")
            viewerA3Unbanned.connect()
            assertTrue(awaitCondition { hostA.roomState()?.viewers?.any { it.displayName == "BannedUser" } == true })
        } finally {
            viewerA3Unbanned?.close()
            viewerA3Banned?.close()
            viewerA2?.close()
            viewerB.close()
            viewerA.close()
            wrongPassViewer.close()
            wrongRoomViewer.close()
            hostB.close()
            hostA.close()
            badTokenHost.close()
            server.stop(CloseReasonCode.SERVER_SHUTDOWN)
        }
    }

    @Test
    fun `parses standalone cli options accurately`() {
        val help = parseCliArgs(arrayOf("--help"))
        assertTrue(help.showHelp)
        assertNull(help.error)

        val custom = parseCliArgs(
            arrayOf(
                "--bind", "127.0.0.1",
                "--port", "25599",
                "--max-viewers", "20",
                "--tick-rate", "15",
                "--passcode", "abc",
                "--host-token", "tok",
                "--single-room",
                "--disable-chat",
            )
        )
        assertNull(custom.error)
        assertEquals("127.0.0.1", custom.config.bindAddress)
        assertEquals(25599, custom.config.port)
        assertEquals(20, custom.config.defaultMaxViewers)
        assertEquals(15, custom.config.defaultTickRate)
        assertEquals("abc", custom.config.defaultPasscode)
        assertEquals("tok", custom.config.requiredHostToken)
        assertFalse(custom.config.allowMultiRoom)
        assertFalse(custom.config.defaultChatEnabled)

        val invalid = parseCliArgs(arrayOf("--port", "99999"))
        assertNotNull(invalid.error)
    }

    @Test
    fun `enforces room full limit chat rate limit and notifies viewers on host close`() {
        val port = findFreePort()
        val server = RelayRoomServer("127.0.0.1", port, 1, 20)
        val hostClient = HostRelayClient("127.0.0.1", port, "Host", DEFAULT_ROOM_CODE, "", "", 1, 20)
        val viewer1 = ViewerRelayClient("127.0.0.1", port, "V1", DEFAULT_ROOM_CODE, "")
        val viewer2 = ViewerRelayClient("127.0.0.1", port, "V2", DEFAULT_ROOM_CODE, "")

        try {
            server.start()
            hostClient.connect()
            assertTrue(awaitCondition { server.activeRoomCount() == 1 })

            viewer1.connect()
            assertTrue(awaitCondition { server.viewerCount() == 1 })

            viewer2.connect()
            assertTrue(awaitCondition { viewer2.consumeLastError()?.errorCode == ErrorCode.ROOM_FULL })

            // Rapid chat spam triggers RATE_LIMITED
            viewer1.sendChat("msg1")
            viewer1.sendChat("msg2")
            assertTrue(awaitCondition { viewer1.consumeLastError()?.errorCode == ErrorCode.RATE_LIMITED })

            server.stop(CloseReasonCode.HOST_CLOSED)
            assertTrue(awaitCondition { viewer1.closePayload()?.reasonCode == CloseReasonCode.HOST_CLOSED })
        } finally {
            viewer2.close()
            viewer1.close()
            hostClient.close()
            server.stop(CloseReasonCode.SERVER_SHUTDOWN)
        }
    }

    @Test
    fun `supports simultaneous rooms across minecraft versions and enforces compatibility per room`() {
        val port = findFreePort()
        val server = RelayRoomServer(
            RelayServerConfig(
                bindAddress = "127.0.0.1",
                port = port,
                defaultMaxViewers = 4,
                defaultTickRate = 20,
                allowMultiRoom = true,
            )
        )

        val host1165 = HostRelayClient("127.0.0.1", port, "OldHost", "1.16.5", "room116", "", "", 4, 20)
        val host1214 = HostRelayClient("127.0.0.1", port, "NewHost", "1.21.4", "room1214", "", "", 4, 20)
        val viewer1164 = ViewerRelayClient("127.0.0.1", port, "V1164", "1.16.4", "room116", "")
        val viewer1211Mismatch = ViewerRelayClient("127.0.0.1", port, "VWrong", "1.21.1", "room116", "")
        val viewer1214 = ViewerRelayClient("127.0.0.1", port, "V1214", "1.21.4", "room1214", "")

        try {
            server.start()
            host1165.connect()
            host1214.connect()
            assertTrue(awaitCondition { server.activeRoomCount() == 2 })

            viewer1164.connect()
            assertTrue(awaitCondition { server.viewerCount("room116") == 1 })
            assertTrue(awaitCondition { viewer1164.roomState()?.mcVersion == "1.16.5" })

            viewer1211Mismatch.connect()
            assertTrue(awaitCondition {
                viewer1211Mismatch.consumeLastError()?.errorCode == ErrorCode.UNSUPPORTED_MC_VERSION
            })

            viewer1214.connect()
            assertTrue(awaitCondition { server.viewerCount("room1214") == 1 })
            assertTrue(awaitCondition { viewer1214.roomState()?.mcVersion == "1.21.4" })
        } finally {
            viewer1214.close()
            viewer1211Mismatch.close()
            viewer1164.close()
            host1214.close()
            host1165.close()
            server.stop(CloseReasonCode.SERVER_SHUTDOWN)
        }
    }
}
