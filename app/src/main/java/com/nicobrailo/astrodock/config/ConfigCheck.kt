package com.nicobrailo.astrodock.config

// A config document checked against ConfigKeys (MANAGED.md). Pure, so it can
// be unit tested: ManagedConfig turns the JSON into maps and writes the result.
//
// A section the document leaves out isn't managed, and stays the device's to
// set. Within a section that is there, a key it leaves out keeps the value
// the device has (a server that knows an older AstroDock mustn't reset what
// it doesn't know about), and so does one whose value can't be used. Keys
// this version doesn't know are ignored. All three are reported.
data class ConfigCheck(
    // The document's own name for itself, reported back once applied
    val rev: String?,
    // What to store, as the preference keeps it: Boolean, Int or String
    val values: Map<ConfigKey, Any>,
    // The sections the document sets, whose settings the device can't change
    val sections: Set<String>,
    val missing: List<String>,
    val unknown: List<String>,
    val invalid: List<Invalid>,
) {
    data class Invalid(val key: String, val reason: String)

    companion object {
        const val REV = "rev"

        fun of(document: Map<String, Any?>, keys: List<ConfigKey> = ConfigKeys.ALL): ConfigCheck {
            val bySection = keys.groupBy { it.section }
            val values = LinkedHashMap<ConfigKey, Any>()
            val sections = LinkedHashSet<String>()
            val missing = ArrayList<String>()
            val unknown = ArrayList<String>()
            val invalid = ArrayList<Invalid>()

            for ((name, content) in document) {
                if (name == REV) continue
                val sectionKeys = bySection[name]
                if (sectionKeys == null) {
                    unknown.add(name)
                    continue
                }
                if (content !is Map<*, *>) {
                    invalid.add(Invalid(name, "expected an object"))
                    continue
                }
                sections.add(name)
                for (key in sectionKeys) {
                    if (!content.containsKey(key.name)) {
                        missing.add(key.path)
                        continue
                    }
                    when (val value = convert(key.type, content[key.name])) {
                        is Converted.Ok -> values[key] = value.value
                        is Converted.Bad -> invalid.add(Invalid(key.path, value.reason))
                    }
                }
                val known = sectionKeys.map { it.name }.toSet()
                for (field in content.keys) {
                    if (field !in known) unknown.add("$name.$field")
                }
            }
            val rev = when (val raw = document[REV]) {
                is String -> raw
                is Number -> raw.toString()
                else -> null
            }
            return ConfigCheck(rev, values, sections, missing, unknown, invalid)
        }

        private sealed interface Converted {
            data class Ok(val value: Any) : Converted
            data class Bad(val reason: String) : Converted
        }

        // Strict about types: the document is written by a program, and a
        // "30" where 30 belongs is more likely a mistake than a convenience
        private fun convert(type: ConfigType, value: Any?): Converted = when (type) {
            ConfigType.Bool ->
                if (value is Boolean) Converted.Ok(value) else Converted.Bad("expected true or false")
            ConfigType.Text ->
                if (value is String) Converted.Ok(value) else Converted.Bad("expected a string")
            is ConfigType.Choice ->
                if (value is String && value in type.values) {
                    Converted.Ok(value)
                } else {
                    Converted.Bad("expected one of ${type.values.sorted().joinToString(", ")}")
                }
            is ConfigType.Number -> {
                val whole = (value as? Number)?.toDouble()?.takeIf { it % 1.0 == 0.0 }?.toLong()
                if (whole == null) {
                    Converted.Bad("expected a whole number")
                } else if (whole !in type.range.first..type.range.last) {
                    Converted.Bad("out of range ${type.range.first}..${type.range.last}")
                } else {
                    Converted.Ok(whole.toInt())
                }
            }
        }
    }
}
