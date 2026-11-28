package dev.hermeskotlin.core.plugins

import dev.hermeskotlin.core.chat.TurnStat
import dev.hermeskotlin.core.connection.ConnectionState
import dev.hermeskotlin.core.connection.GatewayConnection
import dev.hermeskotlin.core.gateway.GatewayUrl
import dev.hermeskotlin.core.network.ApiResult
import dev.hermeskotlin.core.network.HermesJson
import dev.hermeskotlin.core.network.apiCall
import dev.hermeskotlin.core.network.map
import dev.hermeskotlin.core.rpc.RpcException
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A turn as the plugin wrote it (`GET /api/plugins/turn-stats/turns`). */
@Serializable
private data class StoredTurn(
    @SerialName("started_at") val startedAt: Double = 0.0,
    @SerialName("ended_at") val endedAt: Double = 0.0,
    val input: Long = 0,
    val output: Long = 0,
    val reasoning: Long = 0,
    val calls: Long = 0,
    val seconds: Double = 0.0,
    val settled: Boolean = false,
)

@Serializable
private data class TurnsResponse(val turns: List<StoredTurn> = emptyList())

/**
 * The [Turn Stats](https://github.com/yuchi0531/hermes-plugin-turn-stats) plugin's route: what each
 * finished turn of a chat took, kept on the gateway. Hermes counts tokens per session only, so without
 * this a reply read back later has no numbers; with it, the reply under it says what it took.
 */
class TurnStatsApi(
    private val client: HttpClient,
    private val plugins: PluginsApi,
    /** The dashboard socket, which installs plugins; without it, [install] can't. */
    private val connection: GatewayConnection? = null,
) {

    /** Whether the gateway serves the plugin to [profile]. */
    suspend fun installed(url: GatewayUrl, profile: String?): ApiResult<Boolean> =
        plugins.list(url, profile).map { list -> list.any { it.name == PLUGIN } }

    /** The chat's finished turns, oldest first; none when the gateway has no plugin or nothing kept. */
    suspend fun turns(url: GatewayUrl, storedSessionId: String, profile: String?): ApiResult<List<TurnStat>> = apiCall {
        client.get(url.resolve("api/plugins/$PLUGIN/turns")) {
            parameter("session_id", storedSessionId)
            profile?.let { parameter("profile", it) }
        }
    }.map { response ->
        lenientJson.decodeFromString<TurnsResponse>(response.bodyAsText()).turns.mapNotNull { turn ->
            turn.takeIf { it.endedAt > 0 }?.let {
                TurnStat(
                    endedAt = it.endedAt,
                    input = it.input,
                    output = it.output,
                    reasoning = it.reasoning,
                    calls = it.calls,
                    seconds = it.seconds.takeIf { seconds -> seconds >= 0 } ?: 0.0,
                    settled = it.settled,
                )
            }
        }
    }

    /**
     * Puts the plugin on the gateway for [profile]: switched on when a copy is there but off, else installed
     * from its repository at [PLUGIN_REF], a reviewed commit. Throws with the gateway's reason when it can't.
     */
    suspend fun install(url: GatewayUrl, profile: String?) {
        val rpc = (connection?.state?.value as? ConnectionState.Connected)?.client
            ?: throw RpcException(0, "Not connected to the gateway.")
        fun JsonObjectBuilder.scoped() = profile?.let { put("profile", it) }
        val switchedOn = try {
            val reply = rpc.request(
                "plugins.manage",
                buildJsonObject {
                    put("action", "toggle")
                    put("name", PLUGIN)
                    put("enable", true)
                    scoped()
                },
            )
            ((reply as? JsonObject)?.get("ok") as? JsonPrimitive)?.booleanOrNull == true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Refused, or no answer in time: installing still can.
            false
        }
        if (switchedOn && rescanned(url, profile)) return
        rpc.request(
            "plugins.manage",
            buildJsonObject {
                put("action", "install")
                put("identifier", PLUGIN_REPO)
                // A reviewed commit, never whatever the branch holds today: this code runs on the gateway.
                put("ref", PLUGIN_REF)
                put("enable", true)
                scoped()
            },
            timeoutMs = INSTALL_TIMEOUT_MS,
        )
        rescanned(url, profile)
    }

    /** Reads the gateway's plugin list again, so [installed] finds what was just put there. */
    private suspend fun rescanned(url: GatewayUrl, profile: String?): Boolean =
        plugins.list(url, profile).let { list -> (list as? ApiResult.Success)?.value?.any { it.name == PLUGIN } == true }

    companion object {
        const val PLUGIN = "turn-stats"
        const val PLUGIN_REPO = "https://github.com/yuchi0531/hermes-plugin-turn-stats"
        const val PLUGIN_REF = "ab9f1cf5a4b023f42cf0a3fa1a41c79b1a11d82f"

        /** Installing clones a repository and loads it, which can take longer than a chat call. */
        private const val INSTALL_TIMEOUT_MS = 90_000L

        /** The plugin writes `null` for a field it doesn't have; that reads as the field's default. */
        private val lenientJson = Json(HermesJson) { coerceInputValues = true }
    }
}
