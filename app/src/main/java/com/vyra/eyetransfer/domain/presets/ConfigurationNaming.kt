package com.vyra.eyetransfer.domain.presets

object ConfigurationNaming {
    const val MAX_LENGTH = 40

    /** "Configuration 1", "Configuration 2", ... : the smallest number not used yet. */
    fun nextName(prefix: String, existingNames: Collection<String>): String {
        val p = prefix.trim()
        val pattern = Regex("^" + Regex.escape(p) + " (\\d+)$", RegexOption.IGNORE_CASE)
        val used = existingNames.mapNotNull { pattern.matchEntire(it.trim())?.groupValues?.get(1)?.toIntOrNull() }.toSet()
        var n = 1
        while (n in used) n++
        return "$p $n"
    }

    fun clean(raw: String): String =
        raw.replace(Regex("\\p{Cntrl}"), " ").trim().replace(Regex("\\s+"), " ")

    /** Null when [raw] is a usable name; otherwise the reason. [otherNames] excludes the renamed item itself. */
    fun validate(raw: String, otherNames: Collection<String>): ConfigurationError? {
        val name = clean(raw)
        return when {
            name.isEmpty() -> ConfigurationError.NAME_EMPTY
            name.length > MAX_LENGTH -> ConfigurationError.NAME_TOO_LONG
            otherNames.any { it.equals(name, ignoreCase = true) } -> ConfigurationError.NAME_TAKEN
            else -> null
        }
    }

    fun requireValid(raw: String, otherNames: Collection<String>): String {
        validate(raw, otherNames)?.let { throw ConfigurationException(it) }
        return clean(raw)
    }
}
