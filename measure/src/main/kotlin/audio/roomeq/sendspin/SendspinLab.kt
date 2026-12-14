// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import audio.roomeq.measure.parseEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Headless Sendspin validation against a live Music Assistant server.
 *
 * Usage (from repo root, via docker/roomeq-gradle or host Gradle):
 *   ./gradlew :measure:sendspinLab \
 *     -PmassArgs='https://mass.example 443 <optional-player-id>'
 *
 * Reads TOKEN from repo `.env` when MASS_TOKEN is unset. Identity is kept in
 * `tools/.sendspin-lab-creds.json` so the pairing token stays stable.
 */
fun main(args: Array<String>) = runBlocking {
    val host = propOrEnv("massHost", "MASS_HOST")
        ?: args.getOrNull(0)
        ?: error("Set MASS_HOST or pass the host as the first argument")
    val port = propOrEnv("massPort", "MASS_PORT")
        ?: args.getOrNull(1)
        ?: if (host.startsWith("https://") || host.startsWith("wss://")) "443" else "8095"
    val token = propOrEnv("massToken", "MASS_TOKEN")
        ?: readDotEnvToken()
        ?: error("Set MASS_TOKEN or put TOKEN=… in the repo .env")
    val preferredPlayer = propOrEnv("massPlayer", "MASS_PLAYER") ?: args.getOrNull(2)
    val credsFile = File(
        propOrEnv("sendspinCreds", "SENDSPIN_CREDS")
            ?: "tools/.sendspin-lab-creds.json",
    )

    val endpoint = parseEndpoint(host, port)
    println("endpoint ${endpoint.host}:${endpoint.port} secure=${endpoint.secure}")

    val credentials = loadOrCreateCredentials(credsFile)
    println("client_id ${credentials.identity.clientId}")
    println("pairing_token ${credentials.pairingToken()}")
    println("long_term_records ${credentials.records.size}")

    val api = MassApiClient()
    val uplink = SendspinSourceClient()
    try {
        api.connect(endpoint, token)
        val me = api.me()
        println("auth user=${me.optString("username")} role=${me.optString("role")}")
        val instanceId = api.sendspinInstanceId()
        val uri = liveInputUri(instanceId, credentials.identity.clientId)
        println("live_uri $uri")

        val link = uplink.open(
            endpoint = endpoint,
            token = token,
            credentials = credentials,
            clientName = "MA-REQ-lab",
            sourceName = "MA-REQ-lab",
            sampleRate = 48_000,
            liveInputUri = uri,
            deviceInfo = SendspinDeviceInfo("MA-REQ", "lab"),
            onPaired = { next ->
                saveCredentials(credsFile, next)
                println("paired: stored long-term PSK (${next.records.size} records)")
            },
        )

        println("sendspin connected; waiting for source role…")
        coroutineScope {
            val pairJob = async(Dispatchers.IO) {
                try {
                    val player = api.awaitPlayer(credentials.identity.clientId, timeoutMs = 60_000)
                    println(
                        "listed name=${player.optString("name")} " +
                            "needs_setup=${player.optBoolean("needs_setup")} " +
                            "available=${player.optBoolean("available")} " +
                            "type=${player.optString("type")}",
                    )
                    if (player.optBoolean("needs_setup") || player.optBoolean("has_setup_flow")) {
                        println("running config/players/setup…")
                        api.pairSendspinSource(
                            credentials.identity.clientId,
                            credentials.pairingToken(),
                        )
                        println("setup finished")
                    } else {
                        println("setup not required")
                    }
                } catch (e: Exception) {
                    println("auto-pair/setup: ${e.message}")
                }
            }
            try {
                link.awaitReady(timeoutMs = 120_000) { status ->
                    println("status: $status")
                }
            } finally {
                pairJob.cancel()
            }
        }
        println("source ready: ${link.status}")
        println("PASS_CONNECT")

        val targets = linkedSetOf<String>()
        if (!preferredPlayer.isNullOrBlank()) targets += preferredPlayer
        targets += discoverPlayablePlayers(api)
        if (targets.isEmpty()) {
            println("No playback candidate; connect-only pass.")
            link.close()
            return@runBlocking
        }
        println("playback candidates: $targets")

        val sweep = toneSweep(48_000, seconds = 3.0)
        var lastError: Exception? = null
        for (target in targets) {
            println("starting live input on $target → $uri")
            try {
                link.playAndStream(sweep, pace = true) {
                    startLiveInput(api, target, uri)
                }
                println("PASS_STREAM on $target")
                lastError = null
                api.stop(target)
                break
            } catch (e: Exception) {
                lastError = e
                println("STREAM_FAIL on $target: ${e.message}")
                api.stop(target)
            }
        }
        link.close()
        if (lastError != null) throw lastError
    } finally {
        uplink.close()
        api.close()
    }
}

private suspend fun startLiveInput(api: MassApiClient, playerId: String, uri: String) {
    try {
        api.playMedia(playerId, uri)
        println("play_media accepted")
    } catch (e: Exception) {
        println("play_media failed (${e.message}); trying players/cmd/select_source")
        api.selectSource(playerId, uri)
        println("select_source accepted")
    }
}

private suspend fun discoverPlayablePlayers(api: MassApiClient): List<String> {
    val players = api.playersRaw()
    val out = ArrayList<String>()
    for (i in 0 until players.length()) {
        val p = players.optJSONObject(i) ?: continue
        if (!p.optBoolean("available")) continue
        if (p.optString("type") == "source") continue
        val feats = p.optJSONArray("supported_features") ?: JSONArray()
        var selectSource = false
        for (j in 0 until feats.length()) {
            if (feats.optString(j).equals("select_source", ignoreCase = true)) {
                selectSource = true
                break
            }
        }
        val id = p.optString("player_id")
        val name = p.optString("name")
        if (
            selectSource ||
            id.contains("squeezelite", ignoreCase = true) ||
            name.contains("squeezelite", ignoreCase = true) ||
            name.contains("Amplifier", ignoreCase = true) ||
            name.contains("PWA", ignoreCase = true) ||
            name.contains("snapcast", ignoreCase = true)
        ) {
            out += id
            println("candidate $name ($id) select_source=$selectSource")
        }
    }
    return out.take(8)
}

private fun propOrEnv(prop: String, env: String): String? {
    val fromProp = System.getProperty(prop)?.trim()?.takeIf { it.isNotEmpty() }
    if (fromProp != null) return fromProp
    return System.getenv(env)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun readDotEnvToken(): String? {
    val candidates = listOf(
        File(".env"),
        File("/workspace/.env"),
        File(System.getProperty("user.dir"), ".env"),
    )
    for (file in candidates) {
        if (!file.isFile) continue
        for (line in file.readLines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("TOKEN=")) {
                return trimmed.removePrefix("TOKEN=").trim().ifEmpty { null }
            }
        }
    }
    return null
}

private fun loadOrCreateCredentials(file: File): SendspinCredentials {
    if (file.isFile) {
        val obj = JSONObject(file.readText())
        val loaded = sendspinCredentialsFromStored(
            privateKeyB64 = obj.getString("private_key"),
            pairingPskB64 = obj.optString("pairing_psk").ifBlank { null },
            recordsJson = obj.optJSONArray("records")?.toString(),
        )
        if (obj.optString("pairing_psk").isBlank()) {
            saveCredentials(file, loaded)
        }
        return loaded
    }
    val created = newSendspinCredentials()
    saveCredentials(file, created)
    return created
}

private fun saveCredentials(file: File, credentials: SendspinCredentials) {
    val records = JSONArray(credentials.encodeRecords())
    val obj = JSONObject()
        .put("private_key", credentials.encodePrivate())
        .put("client_id", credentials.identity.clientId)
        .put("pairing_psk", credentials.encodePairingPsk())
        .put("records", records)
    file.parentFile?.mkdirs()
    file.writeText(obj.toString(2))
}

private fun toneSweep(sampleRate: Int, seconds: Double): DoubleArray {
    val n = (sampleRate * seconds).toInt()
    val out = DoubleArray(n)
    val freq = 440.0
    for (i in 0 until n) {
        out[i] = 0.2 * sin(2.0 * PI * freq * i / sampleRate)
    }
    return out
}
