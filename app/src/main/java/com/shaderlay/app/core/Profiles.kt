package com.shaderlay.app.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** How the game is found on screen and where the shaded image goes. Mirrors the engine's Config. */
data class AreaConfig(
    /** auto | full | manual */
    val area: String = "auto",
    val manualRect: IntArray? = null,
    val nativeDetect: Boolean = true,
    val nativeOverride: IntArray? = null,
    /** match | integer | fit | stretch */
    val output: String = "match",
    /** auto | black | transparent */
    val background: String = "auto",
    val threshold: Int = 16,
    val smoothOutput: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("area", area)
        manualRect?.let {
            put("manualRect", JSONObject().put("x", it[0]).put("y", it[1]).put("w", it[2]).put("h", it[3]))
        }
        put("nativeDetect", nativeDetect)
        nativeOverride?.let { put("nativeOverride", JSONArray().put(it[0]).put(it[1])) }
        put("output", output)
        put("background", background)
        put("threshold", threshold)
        put("smoothOutput", smoothOutput)
    }

    override fun equals(other: Any?): Boolean =
        other is AreaConfig && toJson().toString() == other.toJson().toString()

    override fun hashCode(): Int = toJson().toString().hashCode()

    companion object {
        fun fromJson(o: JSONObject?): AreaConfig {
            if (o == null) return AreaConfig()
            val r = o.optJSONObject("manualRect")
            val n = o.optJSONArray("nativeOverride")
            return AreaConfig(
                area = o.optString("area", "auto"),
                manualRect = r?.let { intArrayOf(it.getInt("x"), it.getInt("y"), it.getInt("w"), it.getInt("h")) },
                nativeDetect = o.optBoolean("nativeDetect", true),
                nativeOverride = n?.let { intArrayOf(it.getInt(0), it.getInt(1)) },
                output = o.optString("output", "match"),
                background = o.optString("background", "auto"),
                threshold = o.optInt("threshold", 16),
                smoothOutput = o.optBoolean("smoothOutput", false),
            )
        }
    }
}

/** Shader settings for one app, or the default for all apps. */
data class Profile(
    val enabled: Boolean = true,
    val preset: String? = null,
    /** Parameter overrides per preset path. */
    val params: Map<String, Map<String, Float>> = emptyMap(),
    val config: AreaConfig = AreaConfig(),
) {
    fun paramsFor(preset: String?): Map<String, Float> = preset?.let { params[it] } ?: emptyMap()

    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        preset?.let { put("preset", it) }
        put("config", config.toJson())
        val p = JSONObject()
        params.forEach { (preset, values) ->
            val v = JSONObject()
            values.forEach { (k, x) -> v.put(k, x.toDouble()) }
            p.put(preset, v)
        }
        put("params", p)
    }

    companion object {
        fun fromJson(o: JSONObject?): Profile {
            if (o == null) return Profile()
            val params = mutableMapOf<String, Map<String, Float>>()
            o.optJSONObject("params")?.let { p ->
                p.keys().forEach { preset ->
                    val v = p.getJSONObject(preset)
                    params[preset] = v.keys().asSequence().associateWith { v.getDouble(it).toFloat() }
                }
            }
            return Profile(
                enabled = o.optBoolean("enabled", true),
                preset = if (o.has("preset")) o.getString("preset") else null,
                params = params,
                config = AreaConfig.fromJson(o.optJSONObject("config")),
            )
        }
    }
}

/** Persists the default profile and per-app profiles. */
class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    fun load(key: String): Profile? =
        prefs.getString(key, null)?.let { runCatching { Profile.fromJson(JSONObject(it)) }.getOrNull() }

    fun save(key: String, profile: Profile) {
        prefs.edit().putString(key, profile.toJson().toString()).apply()
    }

    fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    /** Packages that have their own profile. */
    fun appKeys(): List<String> = prefs.all.keys.filter { it != DEFAULT }.sorted()

    companion object {
        const val DEFAULT = "default"
    }
}
