package com.rpgautoroller.model

enum class StatType(val label: String, val accentColor: Int) {
    STR("STR", 0xFFEF4444.toInt()),
    AGI("AGI", 0xFF22C55E.toInt()),
    SPI("SPI", 0xFFA855F7.toInt()),
    MND("MND", 0xFF3B82F6.toInt()),
    RES("RES", 0xFFF59E0B.toInt()),
    SPD("SPD", 0xFF06B6D4.toInt());

    companion object {
        val ordered: List<StatType> = entries
    }
}
