// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

private const val CLIENT_ID = "abcdefghijabcdefghijabcdefghijabcdefghijabc"

class SendspinFramingTest {
    @Test
    fun nativeRouteUsesPort8927WithoutTheApiPort() {
        assertEquals(
            "ws://192.0.2.10:8927/sendspin",
            sendspinWebSocketUrl("192.0.2.10", 8095, secure = false, SendspinRoute.Native),
        )
        assertEquals(
            "ws://192.0.2.10:8095/sendspin",
            sendspinWebSocketUrl("192.0.2.10", 8095, secure = false, SendspinRoute.WebserverProxy),
        )
        assertEquals(
            listOf(SendspinRoute.Native, SendspinRoute.WebserverProxy),
            preferredSendspinRoutes(secure = false),
        )
        assertEquals(
            listOf(SendspinRoute.WebserverProxy),
            preferredSendspinRoutes(secure = true),
        )
    }

    @Test
    fun clientStreamStartNamesPcmFormat() {
        val message = clientStreamStart(48_000)
        assertEquals("client-stream/start", message.getString("type"))
        val source = message.getJSONObject("payload").getJSONObject("source")
        assertEquals("pcm", source.getString("codec"))
        assertEquals(2, source.getInt("channels"))
        assertEquals(48_000, source.getInt("sample_rate"))
        assertEquals(16, source.getInt("bit_depth"))
        assertFalse(source.has("codec_header"))
    }

    @Test
    fun clientHelloIsSourceOnlyAndRequiresPairing() {
        // sendspin-kmp: unpaired_access defaults off; source activates only when paired.
        val payload = clientHello("MA-REQ").getJSONObject("payload")
        val roles = payload.getJSONArray("supported_roles")
        assertEquals(1, roles.length())
        assertEquals("source@v1", roles.getString(0))
        assertFalse(payload.has("player@v1_support"))
        assertFalse(payload.has("device_info"))
        assertFalse(payload.getJSONObject("unpaired_access").getBoolean("enabled"))
        val pairingPsk = payload.getJSONObject("supported_pair_methods").getJSONObject("pairing_psk")
        assertEquals(0, pairingPsk.length())
    }

    @Test
    fun clientHelloCarriesDeviceInfo() {
        val payload = clientHello(
            "MA-REQ",
            SendspinDeviceInfo(
                manufacturer = "Google",
                productName = "sdk_gphone64_x86_64",
                softwareVersion = "1.2.3",
            ),
        ).getJSONObject("payload")
        val info = payload.getJSONObject("device_info")
        assertEquals("Google", info.getString("manufacturer"))
        assertEquals("sdk_gphone64_x86_64", info.getString("product_name"))
        assertEquals("1.2.3", info.getString("software_version"))
    }

    @Test
    fun clientInitCarriesTheClientIdAndVersion() {
        val payload = clientInit(CLIENT_ID).getJSONObject("payload")
        assertEquals(CLIENT_ID, payload.getString("client_id"))
        assertEquals(1, payload.getInt("version"))
        assertEquals("25519_ChaChaPoly_SHA256", payload.getString("suite"))
        assertEquals(43, newSendspinIdentity().clientId.length)
    }

    @Test
    fun sourceChunkCarriesTypeTimestampAndStereoPcm() {
        val pcm = stereoPcm16(doubleArrayOf(1.0, 0.0))
        val scale = (32767.0 * 10.0.pow(-3.0 / 20.0)).roundToInt()
        val decoded = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(scale, decoded.short.toInt())
        assertEquals(scale, decoded.short.toInt())
        assertEquals(0, decoded.short.toInt())
        assertEquals(0, decoded.short.toInt())

        val timestamp = 0x0102030405060708L
        val frame = sourceAudioChunk(timestamp, pcm)
        assertEquals(SOURCE_AUDIO_TYPE, frame[0].toInt() and 0xff)
        assertEquals(9 + pcm.size, frame.size)
        val header = ByteBuffer.wrap(frame, 1, 8).order(ByteOrder.BIG_ENDIAN)
        assertEquals(timestamp, header.long)
        assertTrue(frame.copyOfRange(9, frame.size).contentEquals(pcm))
    }

    @Test
    fun chunksStayInsideTheSourceDurationWindow() {
        val frames = chunkFrames(48_000)
        val durationMs = frames * 1000 / 48_000
        assertEquals(CHUNK_MS, durationMs)
        assertTrue(durationMs in 5..150)

        val samples = DoubleArray(frames + 10) { 0.25 }
        val chunks = chunkPcm(stereoPcm16(samples), 48_000, originServerUs = 1_000_000)
        assertEquals(2, chunks.size)
        val firstStamp = ByteBuffer.wrap(chunks[0], 1, 8).order(ByteOrder.BIG_ENDIAN).long
        val secondStamp = ByteBuffer.wrap(chunks[1], 1, 8).order(ByteOrder.BIG_ENDIAN).long
        assertEquals(1_000_000L, firstStamp)
        assertEquals(1_000_000L + CHUNK_MS * 1_000L, secondStamp)
        assertTrue(chunks[0].size > chunks[1].size)
    }

    @Test
    fun jsonPlaintextFrameStartsWithTypeZero() {
        val json = clientStreamStart(44_100).toString()
        val frame = binaryJsonFrame(json)
        assertEquals(JSON_BINARY_TYPE, frame[0].toInt() and 0xff)
        assertEquals(json, frame.copyOfRange(1, frame.size).toString(Charsets.UTF_8))
    }

    @Test
    fun sendspinStatusFailureDetectsKnownFailuresOnly() {
        assertTrue(SendspinStatus.isFailure(SendspinStatus.PRESENCE_FAILED))
        assertTrue(SendspinStatus.isFailure(SendspinStatus.AUTO_PAIR_FAILED))
        assertTrue(SendspinStatus.isFailure("22: You do not have permission"))
        assertFalse(SendspinStatus.isFailure(SendspinStatus.PRESENCE_READY))
        assertFalse(SendspinStatus.isFailure(SendspinStatus.AUTO_PAIRING))
        assertFalse(
            SendspinStatus.isFailure(
                "The Music Assistant login needs permission to configure players later",
            ),
        )
    }

    @Test
    fun liveInputUriUsesTheAudioSourceMediaType() {
        assertEquals(
            "sendspin_source://audio_source/$CLIENT_ID",
            liveInputUri("sendspin_source", CLIENT_ID),
        )
        val withSourcePlugin = JSONArray()
            .put(JSONObject().put("domain", "sendspin").put("instance_id", "sendspin"))
            .put(
                JSONObject()
                    .put("domain", "sendspin_source")
                    .put("instance_id", "sendspin_source_2")
                    .put("enabled", true),
            )
        assertEquals("sendspin_source_2", parseSendspinInstanceId(withSourcePlugin))
        val preferredSource = JSONArray()
            .put(JSONObject().put("domain", "sendspin_source").put("instance_id", "sendspin_source_2"))
            .put(JSONObject().put("domain", "sendspin_source").put("instance_id", "sendspin_source"))
        assertEquals("sendspin_source", parseSendspinInstanceId(preferredSource))
        val legacyOnly = JSONArray()
            .put(JSONObject().put("domain", "airplay").put("instance_id", "airplay"))
            .put(JSONObject().put("domain", "sendspin").put("instance_id", "sendspin_2").put("enabled", true))
        assertEquals("sendspin_2", parseSendspinInstanceId(legacyOnly))
    }

    @Test
    fun clockOffsetUsesTheFirstValidSample() {
        val clock = SendspinClock()
        assertTrue(clock.observe(900_000, 950_000, 960_000, 1_000_000))
        assertEquals(5_000L, clock.offsetUs)
        assertEquals(1_005_000L, clock.serverTime(1_000_000))
        assertFalse(clock.observe(1, 100, 100, 200))
        assertEquals(5_000L, clock.offsetUs)
    }
}

class SendspinSessionTest {
    @Test
    fun startBeforeTheSourceIsActiveSendsNoStream() {
        val session = session()
        session.begin()
        session.onInbound(hello())
        val start = session.onInbound(SourceCommand("start", unsupportedFormat = false))
        assertTrue(start.isEmpty())
        assertEquals(SendspinPhase.AwaitActivate, session.phase)
    }

    @Test
    fun activateWithoutTheSourceRoleStaysInactive() {
        val session = session()
        session.begin()
        session.onInbound(hello())
        val outgoing = session.onInbound(
            ServerActivate(activities = listOf("playback"), activeRoles = listOf("player@v1")),
        )
        assertTrue(outgoing.isEmpty())
        assertEquals(SendspinPhase.Inactive, session.phase)
        assertEquals(SendspinStatus.AWAITING_ALLOW, session.status)
        assertTrue(session.onInbound(SourceCommand("start", false)).isEmpty())
    }

    @Test
    fun startAfterClockSyncEmitsClientStreamStartOnce() {
        val session = session(nowUs = { 1_000_000 })
        session.begin()
        session.onInbound(hello())
        val timeRequest = session.onInbound(
            ServerActivate(activities = listOf("playback"), activeRoles = listOf("source@v1")),
        )
        assertEquals("client/time", typeOf(timeRequest.single()))
        val state = session.onInbound(ServerTime(900_000, 950_000, 960_000))
        assertEquals("client/state", typeOf(state.single()))
        val statePayload = JSONObject((state.single() as SendspinOutgoing.Text).json)
            .getJSONObject("payload")
        assertTrue(statePayload.getBoolean("available"))
        assertEquals("present", statePayload.getJSONObject("source").getString("signal"))
        assertEquals("MA-REQ", statePayload.getJSONObject("source").getString("name"))
        assertEquals(SendspinPhase.AwaitStart, session.phase)

        val started = session.onInbound(SourceCommand("start", false))
        val startJson = JSONObject((started.single() as SendspinOutgoing.Text).json)
        val source = startJson.getJSONObject("payload").getJSONObject("source")
        assertEquals("client-stream/start", startJson.getString("type"))
        assertEquals("pcm", source.getString("codec"))
        assertEquals(2, source.getInt("channels"))
        assertEquals(48_000, source.getInt("sample_rate"))
        assertEquals(16, source.getInt("bit_depth"))
        assertEquals(SendspinPhase.Streaming, session.phase)
        assertTrue(session.onInbound(SourceCommand("start", false)).isEmpty())
    }

    @Test
    fun pairingPskActivateSendsInitAndFinalize() {
        val session = session()
        session.serverId = newSendspinIdentity().clientId
        session.onTransportHandshake(PskCategory.Pairing)
        var stored: ByteArray? = null
        session.pairingListener = SendspinPairingListener { _, psk -> stored = psk.copyOf() }
        session.begin()
        session.onInbound(hello())
        val outgoing = session.onInbound(
            ServerActivate(
                activities = listOf("pairing"),
                activeRoles = emptyList(),
                pairingMethod = "pairing_psk",
            ),
        )
        assertEquals(SendspinPhase.Pairing, session.phase)
        assertEquals(listOf("client/pair-init", "client/pair-finalize"), outgoing.map { typeOf(it) })
        val finalize = JSONObject((outgoing[1] as SendspinOutgoing.Text).json)
            .getJSONObject("payload")
            .getString("long_term_psk")
        assertEquals(43, finalize.length)
        session.onInbound(ServerPairFinalize)
        assertTrue(stored != null && stored!!.size == 32)
    }

    @Test
    fun pairingAbortWhenMatchedPskIsNotPairing() {
        val session = session()
        session.onTransportHandshake(PskCategory.Sentinel)
        session.begin()
        session.onInbound(hello())
        val outgoing = session.onInbound(
            ServerActivate(
                activities = listOf("pairing"),
                activeRoles = emptyList(),
                pairingMethod = "pairing_psk",
            ),
        )
        assertEquals("pair/abort", typeOf(outgoing.single()))
        val reason = JSONObject((outgoing.single() as SendspinOutgoing.Text).json)
            .getJSONObject("payload")
            .getString("reason")
        assertEquals("method_not_supported", reason)
    }

    private fun session(nowUs: () -> Long = { 0L }): SendspinSourceSession {
        return SendspinSourceSession(
            clientId = CLIENT_ID,
            clientName = "MA-REQ",
            sourceName = "MA-REQ",
            sampleRate = 48_000,
            nowUs = nowUs,
        )
    }

    private fun hello(): ServerHello {
        return ServerHello(supportsSource = true, codecs = listOf("flac", "pcm"))
    }

    private fun typeOf(outgoing: SendspinOutgoing): String {
        val text = outgoing as SendspinOutgoing.Text
        return JSONObject(text.json).getString("type")
    }
}

class SendspinCredentialsTest {
    @Test
    fun pairingTokenMatchesTheSpecVector() {
        val clientKey = ByteArray(32) { it.toByte() }
        val pairingPsk = ByteArray(32) { (0xe0 + it).toByte() }
        assertEquals(
            "SP:0AAAQEAYEAUDAOCAJBIFQYDIOB4IBCEQTCQKRMFYYDENBWHA5DYP6BYPC4PSOLZXH5DU6V97M5XXO74HR6LZ7J5PW674PT6X37T6757Y",
            encodePairingToken(clientKey, pairingPsk),
        )
    }

    @Test
    fun longTermLookupRequiresMatchingServerId() {
        val identity = newSendspinIdentity()
        val longTerm = ByteArray(32) { 0x11 }
        val serverId = newSendspinIdentity().clientId
        val credentials = SendspinCredentials(identity, ByteArray(32) { 0x22 })
            .withPairingRecord(serverId, longTerm)
        val selected = credentials.selectPsk(
            pskId = pskId(longTerm),
            categoryWire = "lt",
            serverId = serverId,
            allowSentinelFallback = false,
        )
        assertEquals(PskCategory.LongTerm, selected.category)
        assertTrue(selected.psk.contentEquals(longTerm))
        assertThrows(SendspinException::class.java) {
            credentials.selectPsk(
                pskId = pskId(longTerm),
                categoryWire = "lt",
                serverId = newSendspinIdentity().clientId,
                allowSentinelFallback = false,
            )
        }
    }

    @Test
    fun unknownPskIdDoesNotFallBackToSentinel() {
        val credentials = SendspinCredentials(newSendspinIdentity(), ByteArray(32) { 0x33 })
        assertThrows(SendspinException::class.java) {
            credentials.selectPsk(
                pskId = "not-a-real-psk-id-xxxxxxxxxxxxxxxxxxxxxxx",
                categoryWire = "",
                serverId = newSendspinIdentity().clientId,
                allowSentinelFallback = true,
            )
        }
        val sentinel = credentials.selectPsk(
            pskId = SENTINEL_PSK_ID,
            categoryWire = "",
            serverId = newSendspinIdentity().clientId,
            allowSentinelFallback = true,
        )
        assertEquals(PskCategory.Sentinel, sentinel.category)
    }
}

class SendspinNoiseTest {
    @Test
    fun sentinelConstantsMatchTheSpec() {
        assertEquals("GFsV9tLaSQm9HcFWpKsgYQOr7wFTvNUtkmFwuVz3zoo", SENTINEL_PSK_ID)
        assertEquals(
            "1b5e24dbc1aed95fc2a5a338a90c05df44bd10f5ec1f4cd66cbf86272767b9d3",
            SENTINEL_PSK.joinToString("") { "%02x".format(it) },
        )
    }

    @Test
    fun appendixAResponderMatchesNoiseProtocol() {
        val clientPriv = hex("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20")
        val clientEph = hex("4142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f60")
        val identity = SendspinIdentity(clientPriv, x25519PublicFromPrivate(clientPriv))
        assertEquals("B6N8vBQgk8i3VdwbEOhstCY3StFqqFPtC9_AsrhtHHw", identity.clientId)
        val clientInit =
            """{"payload":{"client_id":"B6N8vBQgk8i3VdwbEOhstCY3StFqqFPtC9_AsrhtHHw","version":1,"suite":"25519_ChaChaPoly_SHA256"},"type":"client/init"}"""
        val serverInit =
            """{"payload":{"server_id":"WGmv9FBUlzLLqu1eXfmzCm2jHLDldCutWtShp2jxpns","version":1},"type":"server/init"}"""
        val prologue = clientInit.toByteArray(Charsets.UTF_8) + serverInit.toByteArray(Charsets.UTF_8)
        val msg1 = hex(
            "244fe3b963e899dd295baffce248d3530f3a9a7479ba063002680ebfe7adad49" +
                "ef18399c61e15c21405c68f1c8ed034a204be1459469b9b1a623c78f797a44ef" +
                "992ceec263b71b14beab339adbcc74cd568e94f8d00e0c9aa7f384a0f00ea9a8" +
                "de4baa2893a7cbe6",
        )
        val credentials = SendspinCredentials(identity, ByteArray(32) { 0x55 })
        val result = SendspinNoiseHandshake(
            identity = identity,
            serverId = "WGmv9FBUlzLLqu1eXfmzCm2jHLDldCutWtShp2jxpns",
            prologue = prologue,
            credentials = credentials,
            ephemeralPrivate = clientEph,
        ).respond(msg1)
        assertEquals(PskCategory.Sentinel, result.matchedCategory)
        assertEquals(
            hex(
                "64b101b1d0be5a8704bd078f9895001fc03e8e9f9522f188dd128d9846d48466" +
                    "cbc5a25cb576c6aa46691ba388e98ce2206d",
            ).toList(),
            result.message2.toList(),
        )
        assertEquals(
            hex("4303e5dfe73ec7ca9e5e1a708fa9aee005807246192a8145056920266e7efbb7").toList(),
            result.handshakeHash.toList(),
        )
        val helloPlain = binaryJsonFrame("""{"type":"server/hello","payload":{"name":"x"}}""")
        val helloCipher = result.transport.decrypt(
            hex(
                "1d8be2dc1c58672e6183a1a82b24f64105ed759a64830d9a533d0ca71be90a6b" +
                    "e5cddf698812bfe15b6b352b5229218903d79c2b9b0ee4a68c2d77924640a0",
            ),
        )
        assertEquals(helloPlain.toList(), helloCipher.toList())
        val emptyJson = byteArrayOf(0) + "{}".toByteArray(Charsets.UTF_8)
        assertEquals(
            hex("ceca79568ab6c25849ac80bd81cdaa751456ec").toList(),
            result.transport.encrypt(emptyJson).toList(),
        )
    }

    private fun hex(value: String): ByteArray {
        val clean = value.replace(Regex("\\s"), "")
        require(clean.length % 2 == 0)
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}

class SendspinLinkTest {
    @Test
    fun streamsChunksOnlyAfterTheServerStartsTheSource() = runBlocking {
        var played = false
        val transport = ScriptedTransport(
            listOf(
                ServerInit("server", 1),
                ServerHello(true, listOf("pcm", "flac")),
                Ignored("group/update"),
                ServerActivate(listOf("playback"), listOf("source@v1")),
                ServerTime(900_000, 950_000, 960_000),
            ),
        )
        val link = link(transport, nowUs = { 1_000_000 })
        link.awaitReady()
        assertEquals(SendspinStatus.WAITING, link.status)
        link.playAndStream(doubleArrayOf(0.5, -0.5), pace = false) {
            played = true
            transport.enqueue(SourceCommand("start", false))
        }
        assertTrue(played)
        val types = transport.sent.map { outgoing ->
            when (outgoing) {
                is SendspinOutgoing.Text -> JSONObject(outgoing.json).getString("type")
                is SendspinOutgoing.Binary -> "source-audio"
            }
        }
        assertEquals(
            listOf(
                "client/init",
                "client/hello",
                "client/time",
                "client/state",
                "client-stream/start",
                "source-audio",
                "client-stream/end",
            ),
            types,
        )
        val audio = transport.sent.filterIsInstance<SendspinOutgoing.Binary>().single().frame
        assertEquals(SOURCE_AUDIO_TYPE, audio[0].toInt() and 0xff)
        assertTrue(audio.size > 9)
    }

    private fun link(
        transport: ScriptedTransport,
        nowUs: () -> Long = { 1_000_000 },
    ): SendspinLink {
        val session = SendspinSourceSession(
            clientId = CLIENT_ID,
            clientName = "MA-REQ",
            sourceName = "MA-REQ",
            sampleRate = 48_000,
            nowUs = nowUs,
        )
        return SendspinLink(transport, session, "sendspin_source://audio_source/$CLIENT_ID", nowUs)
    }
}

private class ScriptedTransport(messages: List<SendspinInbound>) : SendspinTransport {
    val sent = ArrayList<SendspinOutgoing>()
    private val inbound = ArrayDeque(messages)

    fun enqueue(message: SendspinInbound) {
        inbound.addLast(message)
    }

    override suspend fun send(outgoing: SendspinOutgoing) {
        sent += outgoing
    }

    override suspend fun receive(timeoutMs: Long): SendspinInbound {
        return inbound.removeFirstOrNull() ?: throw SendspinException("no further Sendspin message")
    }

    override fun close() {}
}
