package dev.hermeskotlin.core.plugins

import dev.hermeskotlin.core.chat.TurnStat
import dev.hermeskotlin.core.connection.ConnectionState
import dev.hermeskotlin.core.connection.GatewayConnection
import dev.hermeskotlin.core.gateway.GatewayUrl
import dev.hermeskotlin.core.network.ApiResult
import dev.hermeskotlin.core.network.HermesJson
import dev.hermeskotlin.core.network.apiCall
import dev.hermeskotlin.core.network.map
import dev.hermeskotlin.core.rpc.JsonRpcClient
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
        plugins.list(url, profile).map { list -> list.any { it.name in PLUGIN_NAMES } }

    /**
     * Whether the plugin's route answers: a plugin installed while the gateway runs may have its page and
     * route mounted only after a restart, so this says what an empty [turns] means.
     */
    suspend fun answers(url: GatewayUrl, profile: String?): Boolean = apiCall {
        client.get(url.resolve("api/plugins/$PLUGIN/health")) {
            profile?.let { parameter("profile", it) }
        }
    } is ApiResult.Success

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
        // A copy already installed but switched off only needs switching on.
        if (switchOn(rpc, profile) && rescanned(url, profile)) return
        val installed = runCatching {
            rpc.request(
                "plugins.manage",
                buildJsonObject {
                    put("action", "install")
                    put("identifier", PLUGIN_REPO)
                    // A reviewed commit, never whatever the branch holds today: this code runs on the gateway.
                    put("ref", PLUGIN_REF)
                    put("enable", true)
                    // A copy from before — installed by hand, or by an attempt that never switched it on — is
                    // replaced in place: the gateway refuses a plain install of one that already exists.
                    put("force", true)
                    profile?.let { put("profile", it) }
                },
                timeoutMs = INSTALL_TIMEOUT_MS,
            )
        }
        // Installing writes the enabled set too; a gateway that only does so on a toggle gets one more, and
        // the list decides.
        switchOn(rpc, profile)
        if (!rescanned(url, profile)) {
            installed.exceptionOrNull()?.let { throw RpcException(0, it.message ?: "") }
            throw RpcException(0, "The gateway installed $PLUGIN but doesn't list it yet. Restart the gateway, then check again.")
        }
    }

    /**
     * Switches the plugin on or off on the gateway (`plugins.manage toggle`): off, it records nothing and the
     * gateway serves neither its page nor its route. Throws with the gateway's reason when it refuses.
     */
    suspend fun setEnabled(url: GatewayUrl, profile: String?, enabled: Boolean) {
        val rpc = (connection?.state?.value as? ConnectionState.Connected)?.client
            ?: throw RpcException(0, "Not connected to the gateway.")
        if (!switchOn(rpc, profile, enabled)) throw RpcException(0, "The gateway didn't change $PLUGIN.")
        if (!enabled) return
        // Switching on a plugin the gateway has never listed needs the rest of the install.
        if (!rescanned(url, profile)) install(url, profile)
    }

    /** `plugins.manage toggle enable`: true when the gateway says it took. */
    private suspend fun switchOn(rpc: JsonRpcClient, profile: String?, enabled: Boolean = true): Boolean = try {
        val reply = rpc.request(
            "plugins.manage",
            buildJsonObject {
                put("action", "toggle")
                put("name", PLUGIN)
                put("enable", enabled)
                profile?.let { put("profile", it) }
            },
        )
        ((reply as? JsonObject)?.get("ok") as? JsonPrimitive)?.booleanOrNull == true
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        // Refused (a name it doesn't have yet, say), or no answer in time: installing still can.
        false
    }

    /** Reads the gateway's plugin list again, so [installed] finds what was just put there. */
    private suspend fun rescanned(url: GatewayUrl, profile: String?): Boolean =
        plugins.list(url, profile).let { list -> (list as? ApiResult.Success)?.value?.any { it.name in PLUGIN_NAMES } == true }

    companion object {
        const val PLUGIN = "turn-stats"

        /** Every name a copy answers to: the manifest's, and the directory an older install left it in. */
        private val PLUGIN_NAMES = setOf(PLUGIN, "hermes-plugin-turn-stats")
        const val PLUGIN_REPO = "https://github.com/yuchi0531/hermes-plugin-turn-stats"
        const val PLUGIN_REF = "29c1afad0722be23e93bea46b34923d93795732b"

        /** Installing clones a repository and loads it, which can take longer than a chat call. */
        private const val INSTALL_TIMEOUT_MS = 90_000L

        /** The plugin writes `null` for a field it doesn't have; that reads as the field's default. */
        private val lenientJson = Json(HermesJson) { coerceInputValues = true }
    }
}
