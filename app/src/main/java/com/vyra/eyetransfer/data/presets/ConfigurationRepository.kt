package com.vyra.eyetransfer.data.presets

import com.vyra.eyetransfer.domain.presets.Configuration
import com.vyra.eyetransfer.domain.presets.ConfigurationError
import com.vyra.eyetransfer.domain.presets.ConfigurationException
import com.vyra.eyetransfer.domain.presets.ConfigurationNaming
import com.vyra.eyetransfer.domain.presets.ConfigurationStore
import com.vyra.eyetransfer.domain.presets.EditingParameters
import java.util.UUID

/**
 * Create / update / rename / delete / activate. Blocking (call it off the main thread) and
 * synchronized, so operations never interleave. I/O failures propagate as IOException;
 * rule violations as [ConfigurationException].
 */
class ConfigurationRepository(
    private val store: ConfigurationStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString() }
) {
    @Synchronized
    fun list(): List<Configuration> = store.list()

    /** The active configuration, or null when none is active or it no longer exists. */
    @Synchronized
    fun active(): Configuration? = store.activeId()?.let { store.get(it) }

    @Synchronized
    fun activeId(): String? = active()?.id

    /** New configuration with an automatic name ("Configuration 1", ...) holding [parameters]. It becomes active. */
    @Synchronized
    fun create(namePrefix: String, parameters: EditingParameters): Configuration {
        val name = ConfigurationNaming.nextName(namePrefix, store.list().map { it.name })
        val now = clock()
        val created = Configuration(newId(), name, now, now, parameters.withKnownModules())
        store.save(created)
        store.setActiveId(created.id)
        return created
    }

    /** Overwrites the saved parameters with [parameters]. */
    @Synchronized
    fun updateParameters(id: String, parameters: EditingParameters): Configuration {
        val existing = store.get(id) ?: throw ConfigurationException(ConfigurationError.NOT_FOUND)
        val updated = existing.copy(parameters = parameters.withKnownModules(), updatedAt = clock())
        store.save(updated)
        return updated
    }

    @Synchronized
    fun rename(id: String, rawName: String): Configuration {
        val existing = store.get(id) ?: throw ConfigurationException(ConfigurationError.NOT_FOUND)
        val others = store.list().filter { it.id != id }.map { it.name }
        val renamed = existing.copy(name = ConfigurationNaming.requireValid(rawName, others))
        store.save(renamed)
        return renamed
    }

    @Synchronized
    fun delete(id: String) {
        val wasActive = store.activeId() == id
        store.delete(id)
        if (wasActive) store.setActiveId(null)
    }

    /** Makes [id] the active configuration and returns it (the caller applies its parameters). */
    @Synchronized
    fun activate(id: String): Configuration {
        val config = store.get(id) ?: throw ConfigurationException(ConfigurationError.NOT_FOUND)
        store.setActiveId(id)
        return config
    }
}
