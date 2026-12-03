package com.vyra.eyetransfer.domain.presets

/** Feature areas a configuration has room for. [id] is the stable key used in the stored file. */
enum class EditingModule(val id: String) {
    EYE_TRANSFER("eyeTransfer"),
    PHILTRUM("philtrum"),
    JAW("jaw"),
    CHEEKS("cheeks")
}

/** A stored parameter value. Only plain JSON-compatible types, so new parameters need no format change. */
sealed interface ParamValue {
    data class Num(val value: Double) : ParamValue
    data class Bool(val value: Boolean) : ParamValue
    data class Text(val value: String) : ParamValue
}

/**
 * Parameters of one module. [version] belongs to the module, so one module can change its
 * parameters without touching the others. No module defines any parameter yet.
 */
data class ModuleState(
    val version: Int = 1,
    val values: Map<String, ParamValue> = emptyMap()
)

/**
 * All editing parameters, keyed by module id. Unknown module ids (written by a newer app
 * version) are kept as they are and written back unchanged.
 * Never contains photos or videos.
 */
data class EditingParameters(val modules: Map<String, ModuleState>) {
    fun module(module: EditingModule): ModuleState = modules[module.id] ?: ModuleState()

    fun withModule(module: EditingModule, state: ModuleState): EditingParameters =
        copy(modules = modules + (module.id to state))

    /** Makes sure every known module has an entry, so the stored structure is always complete. */
    fun withKnownModules(): EditingParameters {
        val defaults = EditingModule.values().associate { it.id to ModuleState() }
        return copy(modules = defaults + modules)
    }

    companion object {
        fun empty(): EditingParameters = EditingParameters(emptyMap()).withKnownModules()
    }
}
