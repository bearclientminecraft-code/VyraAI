package com.vyra.eyetransfer.domain.presets

/** A named, saved set of editing parameters. Holds no media: only [parameters]. */
data class Configuration(
    val id: String,
    val name: String,
    val createdAt: Long,
    /** When the parameters were last saved into this configuration. Renaming does not change it. */
    val updatedAt: Long,
    val parameters: EditingParameters
)

enum class ConfigurationError { NAME_EMPTY, NAME_TOO_LONG, NAME_TAKEN, NOT_FOUND }

class ConfigurationException(val error: ConfigurationError) : Exception(error.name)

/** Persistent storage for configurations. Implementations must never expose half-written data. */
interface ConfigurationStore {
    /** All readable configurations, oldest first. Damaged or too-new files are skipped, not deleted. */
    fun list(): List<Configuration>

    fun get(id: String): Configuration?

    /** Creates or atomically replaces the configuration with the same id. */
    fun save(configuration: Configuration)

    fun delete(id: String)

    fun activeId(): String?

    fun setActiveId(id: String?)
}
