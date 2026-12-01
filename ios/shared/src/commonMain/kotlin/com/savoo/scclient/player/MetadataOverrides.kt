package com.savoo.scclient.player

import com.savoo.scclient.compat.Context
import kotlinx.serialization.json.*

data class MetaOverride(val artist: String, val title: String)

class MetadataOverrides(context: Context) {
    private val prefs = context.getSharedPreferences("metadata_overrides", Context.MODE_PRIVATE)

    fun get(trackId: Long): MetaOverride? {
        val raw = prefs.getString("t$trackId", null) ?: return null
        return runCatching {
            val o = Json.parseToJsonElement(raw).jsonObject
            MetaOverride(o["a"]!!.jsonPrimitive.content, o["t"]!!.jsonPrimitive.content)
        }.getOrNull()
    }

    fun set(trackId: Long, artist: String, title: String) {
        val json = buildJsonObject { put("a", artist.trim()); put("t", title.trim()) }
        prefs.edit().putString("t$trackId", json.toString()).apply()
    }

    fun clear(trackId: Long) {
        prefs.edit().remove("t$trackId").apply()
    }
}
