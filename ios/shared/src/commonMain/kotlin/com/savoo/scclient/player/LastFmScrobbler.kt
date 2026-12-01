package com.savoo.scclient.player

import com.savoo.scclient.compat.Context
import com.savoo.scclient.data.model.Track
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Parameters
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okio.ByteString.Companion.encodeUtf8

class LastFmScrobbler(context: Context) {
    private val apiKey = "36db3fef0bb3bcefc82099a6dea06c11"
    private val secret = "545224b83e6966a4a2acba353209d06f"
    private val prefs = context.getSharedPreferences("lastfm", Context.MODE_PRIVATE)
    private val client = HttpClient()
    private val mutex = Mutex()
    private val overrides = MetadataOverrides(context)
    private class Pending(val artist: String, val title: String, val ts: Long)

    private val sessionKey: String? get() = prefs.getString("sk", null)
    val isLoggedIn: Boolean get() = sessionKey != null

    fun logout() { prefs.edit().remove("sk").apply() }

    private suspend fun call(params: Map<String, String>): JsonObject {
        val p = params + ("api_key" to apiKey)
        // Last.fm wants: every param name+value, sorted by name, plus the secret, MD5-hashed.
        // "format" is deliberately left out of the signature.
        val sig = (p.keys.sorted().joinToString("") { it + p[it] } + secret)
            .encodeUtf8().md5().hex()
        val response = client.submitForm(
            url = "https://ws.audioscrobbler.com/2.0/",
            formParameters = Parameters.build {
                p.forEach { (k, v) -> append(k, v) }
                append("api_sig", sig)
                append("format", "json")
            }
        )
        val json = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        json["error"]?.let { error("Last.fm error ${it.jsonPrimitive.content}") }
        return json
    }

    /** Returns true if login worked. The password is only used here and never saved. */
    suspend fun login(username: String, password: String): Boolean = runCatching {
        val json = call(mapOf(
            "method" to "auth.getMobileSession",
            "username" to username,
            "password" to password,
        ))
        val key = json["session"]!!.jsonObject["key"]!!.jsonPrimitive.content
        prefs.edit().putString("sk", key).apply()
    }.isSuccess

    // SoundCloud titles are often "Artist - Song"; otherwise use the uploader's name.
    private fun split(track: Track): Pair<String, String> {
        overrides.get(track.id)?.let { return it.artist to it.title }
        val parts = track.title.split(" - ", limit = 2)
        return if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank())
            parts[0].trim() to parts[1].trim()
        else track.user.username to track.title
    }

    suspend fun nowPlaying(track: Track) {
        val sk = sessionKey ?: return
        val (artist, title) = split(track)
        runCatching {
            call(mapOf(
                "method" to "track.updateNowPlaying",
                "artist" to artist, "track" to title,
                "duration" to (track.durationMs / 1000).toString(),
                "sk" to sk,
            ))
        }
    }

    suspend fun scrobble(track: Track, startedAtSec: Long) {
        if (sessionKey == null) return
        val (artist, title) = split(track)
        if (artist.isBlank() || title.isBlank()) return
        mutex.withLock {
            val list = loadPending()
            list.add(Pending(artist, title, startedAtSec))
            while (list.size > 500) list.removeAt(0)
            val sk = sessionKey ?: return
            val iterator = list.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                val ok = runCatching {
                    call(mapOf(
                        "method" to "track.scrobble",
                        "artist" to item.artist, "track" to item.title,
                        "timestamp" to item.ts.toString(), "sk" to sk,
                    ))
                }.isSuccess
                if (ok) iterator.remove() else break   // offline: keep the rest for next time
            }
            savePending(list)
        }
    }

    private fun loadPending(): MutableList<Pending> {
        val raw = prefs.getString("pending", null) ?: return mutableListOf()
        return runCatching {
            Json.parseToJsonElement(raw).jsonArray.map {
                val o = it.jsonObject
                Pending(o["a"]!!.jsonPrimitive.content, o["t"]!!.jsonPrimitive.content, o["ts"]!!.jsonPrimitive.long)
            }.toMutableList()
        }.getOrElse { mutableListOf() }
    }

    private fun savePending(list: List<Pending>) {
        val json = buildJsonArray {
            list.forEach { add(buildJsonObject { put("a", it.artist); put("t", it.title); put("ts", it.ts) }) }
        }
        prefs.edit().putString("pending", json.toString()).apply()
    }
}
