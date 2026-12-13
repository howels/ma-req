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
    fun clientHelloIsSourceOnlyAndUnpairedAccessIsOff() {
        val payload = clientHello("Room EQ").getJSONObject("payload")
        val roles = payload.getJSONArray("supported_roles")
        assertEquals(1, roles.length())
        assertEquals("source@v1", roles.getString(0))
        assertFalse(payload.has("player@v1_support"))
        assertFalse(payload.getJSONObject("unpaired_access").getBoolean("enabled"))
        assertEquals(
            "operator",
            payload.getJSONObject("supported_pair_methods")
                .getJSONObject("pairing_psk")
                .getJSONArray("locations")
                .getString(0),
        )
    }

    @Test
    fun clientInitCarriesTheClientIdAndVersion() {
        val payload = clientInit(CLIENT_ID).getJSONObject("payload")
        assertEquals(CLIENT_ID, payload.getString("client_id"))
        assertEquals(1, payload.getInt("version"))
        assertEquals("25519_ChaChaPoly_SHA256", payload.getString("suite"))
        assertEquals(43, newSendspinClientId().length)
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
    fun liveInputUriUsesTheAudioSourceMediaType() {
        assertEquals(
            "sendspin://audio_source/$CLIENT_ID",
            liveInputUri("sendspin", CLIENT_ID),
        )
        val providers = JSONArray()
            .put(JSONObject().put("domain", "airplay").put("instance_id", "airplay"))
            .put(JSONObject().put("domain", "sendspin").put("instance_id", "sendspin_2").put("enabled", true))
        assertEquals("sendspin_2", parseSendspinInstanceId(providers))
        val preferred = JSONArray()
            .put(JSONObject().put("domain", "sendspin").put("instance_id", "sendspin_2"))
            .put(JSONObject().put("domain", "sendspin").put("instance_id", "sendspin"))
        assertEquals("sendspin", parseSendspinInstanceId(preferred))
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
        assertEquals(SendspinStatus.INACTIVE, session.status)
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
        assertEquals("Room EQ sweep", statePayload.getJSONObject("source").getString("name"))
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

    private fun session(nowUs: () -> Long = { 0L }): SendspinSourceSession {
        return SendspinSourceSession(
            clientId = CLIENT_ID,
            clientName = "Room EQ",
            sourceName = "Room EQ sweep",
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

class SendspinLinkTest {
    @Test
    fun noiseHandshakeFailsBeforePlayback() = runBlocking {
        val transport = ScriptedTransport(listOf(ServerInit("server", 1), NoiseHandshake("aa")))
        val link = link(transport)
        val error = assertThrows(SendspinException::class.java) {
            runBlocking { link.awaitReady() }
        }
        assertEquals(SendspinStatus.NOISE, error.message)
        assertTrue(transport.sent.none { it is SendspinOutgoing.Binary })
        assertTrue(transport.sent.none { it is SendspinOutgoing.Text && JSONObject((it as SendspinOutgoing.Text).json).getString("type") == "client/hello" })
        assertEquals("client/init", JSONObject((transport.sent.single() as SendspinOutgoing.Text).json).getString("type"))
    }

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
            clientName = "Room EQ",
            sourceName = "Room EQ sweep",
            sampleRate = 48_000,
            nowUs = nowUs,
        )
        return SendspinLink(transport, session, "sendspin://audio_source/$CLIENT_ID", nowUs)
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
