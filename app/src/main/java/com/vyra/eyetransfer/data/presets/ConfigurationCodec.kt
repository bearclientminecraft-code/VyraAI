package com.vyra.eyetransfer.data.presets

import com.vyra.eyetransfer.core.json.MiniJson
import com.vyra.eyetransfer.domain.presets.Configuration
import com.vyra.eyetransfer.domain.presets.EditingParameters
import com.vyra.eyetransfer.domain.presets.ModuleState
import com.vyra.eyetransfer.domain.presets.ParamValue

class ConfigurationFormatException(message: String, val unsupportedVersion: Boolean = false) : Exception(message)

/**
 * File format of one configuration (JSON):
 * ```
 * { "schemaVersion": 1, "id": "...", "name": "...", "createdAt": ms, "updatedAt": ms,
 *   "modules": { "eyeTransfer": { "version": 1, "values": { "<key>": number | boolean | string } }, ... } }
 * ```
 * Evolution: bump [CURRENT_VERSION] and add a step to [MIGRATIONS] that turns version N into N+1.
 * Files with a newer schemaVersion than this app knows are rejected (and left on disk untouched).
 */
object ConfigurationCodec {
    const val CURRENT_VERSION = 1

    /** MIGRATIONS[n] converts a version-n document into version n+1. Empty while only v1 exists. */
    private val MIGRATIONS: Map<Int, (Map<String, Any?>) -> Map<String, Any?>> = emptyMap()

    fun encode(c: Configuration): String {
        val params = c.parameters.withKnownModules()
        val modules = LinkedHashMap<String, Any?>()
        for ((id, state) in params.modules) {
            val values = LinkedHashMap<String, Any?>()
            for ((k, v) in state.values) {
                values[k] = when (v) {
                    is ParamValue.Num -> v.value
                    is ParamValue.Bool -> v.value
                    is ParamValue.Text -> v.value
                }
            }
            modules[id] = linkedMapOf("version" to state.version.toLong(), "values" to values)
        }
        val root = linkedMapOf<String, Any?>(
            "schemaVersion" to CURRENT_VERSION.toLong(),
            "id" to c.id,
            "name" to c.name,
            "createdAt" to c.createdAt,
            "updatedAt" to c.updatedAt,
            "modules" to modules
        )
        return MiniJson.stringify(root)
    }

    fun decode(text: String): Configuration {
        val parsed = try {
            MiniJson.parse(text)
        } catch (e: MiniJson.ParseException) {
            throw ConfigurationFormatException("Not valid JSON")
        }
        @Suppress("UNCHECKED_CAST")
        var doc = (parsed as? Map<String, Any?>) ?: throw ConfigurationFormatException("Root must be an object")
        var version = (doc["schemaVersion"] as? Long)?.toInt() ?: throw ConfigurationFormatException("schemaVersion is missing")
        if (version > CURRENT_VERSION) {
            throw ConfigurationFormatException("Written by a newer app version ($version)", unsupportedVersion = true)
        }
        if (version < 1) throw ConfigurationFormatException("Invalid schemaVersion")
        while (version < CURRENT_VERSION) {
            val step = MIGRATIONS[version] ?: throw ConfigurationFormatException("No migration from version $version")
            doc = step(doc)
            version++
        }

        val id = doc["id"] as? String ?: throw ConfigurationFormatException("id is missing")
        val name = doc["name"] as? String ?: throw ConfigurationFormatException("name is missing")
        val created = doc["createdAt"] as? Long ?: throw ConfigurationFormatException("createdAt is missing")
        val updated = doc["updatedAt"] as? Long ?: throw ConfigurationFormatException("updatedAt is missing")
        val rawModules = doc["modules"] as? Map<*, *> ?: throw ConfigurationFormatException("modules is missing")

        val modules = LinkedHashMap<String, ModuleState>()
        for ((key, value) in rawModules) {
            val moduleId = key as? String ?: throw ConfigurationFormatException("Bad module key")
            val m = value as? Map<*, *> ?: throw ConfigurationFormatException("Module '$moduleId' must be an object")
            val moduleVersion = (m["version"] as? Long)?.toInt() ?: 1
            val rawValues = m["values"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
            val values = LinkedHashMap<String, ParamValue>()
            for ((k, v) in rawValues) {
                val paramKey = k as? String ?: throw ConfigurationFormatException("Bad parameter key")
                values[paramKey] = when (v) {
                    is Long -> ParamValue.Num(v.toDouble())
                    is Double -> ParamValue.Num(v)
                    is Boolean -> ParamValue.Bool(v)
                    is String -> ParamValue.Text(v)
                    else -> throw ConfigurationFormatException("Unsupported value for '$moduleId.$paramKey'")
                }
            }
            modules[moduleId] = ModuleState(moduleVersion, values)
        }
        return Configuration(id, name, created, updated, EditingParameters(modules).withKnownModules())
    }
}
