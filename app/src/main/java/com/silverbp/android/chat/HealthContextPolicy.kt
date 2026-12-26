package com.silverbp.android.chat

enum class HealthContextScope { Chat, Coach }

/** Stable values for DataStore, backups and SETTINGS_KV. Enum ordinals are never persisted. */
enum class HealthCategory(val raw: String) {
    BloodPressure("bp"),
    Glucose("glucose"),
    Weight("weight"),
    Exercise("exercise"),
    Sleep("sleep"),
    Diet("diet"),
    Medication("medication"),
}

/** One atomic preference per scope. Turning off sharing preserves the user's selection. */
data class HealthContextPolicy(
    val includeHealthContext: Boolean,
    val categories: Set<HealthCategory>,
    val includeNotes: Boolean = false,
    val includeIdentifiers: Boolean = false,
    val reviewBeforeSend: Boolean = true,
) {
    val enabledCategories: Set<HealthCategory>
        get() = if (includeHealthContext) categories else emptySet()

    /** Use declaration order so logically identical selections always have the same fingerprint. */
    fun encode(): String {
        val names = HealthCategory.entries.filter { it in categories }.joinToString(",") { it.raw }
        return "v1|$includeHealthContext|$includeNotes|$includeIdentifiers|$reviewBeforeSend|$names"
    }

    companion object {
        fun defaults(scope: HealthContextScope): HealthContextPolicy = when (scope) {
            HealthContextScope.Chat -> HealthContextPolicy(
                includeHealthContext = true,
                categories = setOf(HealthCategory.BloodPressure, HealthCategory.Glucose, HealthCategory.Exercise),
            )
            // The old Chat switch never granted permission to Coach.
            HealthContextScope.Coach -> HealthContextPolicy(false, HealthCategory.entries.toSet())
        }

        /** Invalid and future formats are rejected as a whole, including unknown categories. */
        fun decode(raw: String): HealthContextPolicy? {
            if (raw.length > 128) return null
            val fields = raw.split('|')
            if (fields.size != 6 || fields[0] != "v1") return null
            val selected = linkedSetOf<HealthCategory>()
            if (fields[5].isNotEmpty()) {
                for (name in fields[5].split(',')) {
                    val category = HealthCategory.entries.firstOrNull { it.raw == name } ?: return null
                    if (!selected.add(category)) return null
                }
            }
            return HealthContextPolicy(
                includeHealthContext = fields[1].toBooleanStrictOrNull() ?: return null,
                categories = selected,
                includeNotes = fields[2].toBooleanStrictOrNull() ?: return null,
                includeIdentifiers = fields[3].toBooleanStrictOrNull() ?: return null,
                reviewBeforeSend = fields[4].toBooleanStrictOrNull() ?: return null,
            )
        }

        /** Missing means a pre-F06 install. Malformed data and conflicting revocations fail closed. */
        fun fromStored(
            scope: HealthContextScope,
            raw: String?,
            legacyChatIncludeRecords: Boolean? = null,
        ): HealthContextPolicy {
            val policy = if (raw == null) {
                defaults(scope)
            } else {
                decode(raw) ?: defaults(scope).copy(includeHealthContext = false)
            }
            // An empty selection also exports as false. Preserve that empty selection even
            // when the user left the master toggle on, so it can be edited independently.
            return if (scope == HealthContextScope.Chat && legacyChatIncludeRecords == false &&
                policy.categories.isNotEmpty()
            ) {
                policy.copy(includeHealthContext = false)
            } else policy
        }
    }
}
