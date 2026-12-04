package com.rpgautoroller.model

data class StatBound(
    val min: Int? = null
) {
    val isActive: Boolean
        get() = min != null

    fun matches(value: Int?): Boolean {
        if (!isActive) return true
        if (value == null) return false
        return value >= min!!
    }
}

data class RollCriteria(
    val statBounds: Map<StatType, StatBound> = emptyMap()
) {
    fun hasAnyCriteria(): Boolean = statBounds.values.any { it.isActive }

    fun evaluate(readStats: Map<StatType, Int?>): Boolean {
        if (!hasAnyCriteria()) return false

        for (stat in StatType.ordered) {
            val bound = statBounds[stat] ?: continue
            if (!bound.matches(readStats[stat])) {
                return false
            }
        }
        return true
    }
}

data class RollResult(
    val rollCount: Int,
    val stats: Map<StatType, Int?>,
    val matched: Boolean
)
