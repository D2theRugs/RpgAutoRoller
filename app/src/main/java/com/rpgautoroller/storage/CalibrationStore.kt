package com.rpgautoroller.storage

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import com.rpgautoroller.model.OverlayConfig
import com.rpgautoroller.model.StatType

class CalibrationStore(context: Context) {

    private val prefs = context.getSharedPreferences("rpg_auto_roller_calibration", Context.MODE_PRIVATE)

    fun save(config: OverlayConfig) {
        prefs.edit().apply {
            putBoolean(KEY_HAS_SAVED, true)
            putInt(KEY_RND_X, config.randomizeTarget.x)
            putInt(KEY_RND_Y, config.randomizeTarget.y)
            for ((stat, rect) in config.statBoxes) {
                putInt("${stat.label}_L", rect.left)
                putInt("${stat.label}_T", rect.top)
                putInt("${stat.label}_R", rect.right)
                putInt("${stat.label}_B", rect.bottom)
            }
            putInt("PTS_L", config.pointsBox.left)
            putInt("PTS_T", config.pointsBox.top)
            putInt("PTS_R", config.pointsBox.right)
            putInt("PTS_B", config.pointsBox.bottom)
            apply()
        }
    }

    fun load(screenWidth: Int, screenHeight: Int): OverlayConfig {
        val defaults = OverlayConfig.defaultForScreen(screenWidth, screenHeight)
        if (!prefs.getBoolean(KEY_HAS_SAVED, false)) {
            return defaults
        }

        val tapTarget = Point(
            prefs.getInt(KEY_RND_X, defaults.randomizeTarget.x).coerceIn(0, screenWidth),
            prefs.getInt(KEY_RND_Y, defaults.randomizeTarget.y).coerceIn(0, screenHeight)
        )

        val boxes = LinkedHashMap<StatType, Rect>()
        for (stat in StatType.ordered) {
            val def = defaults.statBoxes.getValue(stat)
            val l = prefs.getInt("${stat.label}_L", def.left).coerceIn(0, screenWidth - 20)
            val t = prefs.getInt("${stat.label}_T", def.top).coerceIn(0, screenHeight - 20)
            val r = prefs.getInt("${stat.label}_R", def.right).coerceIn(l + 20, screenWidth)
            val b = prefs.getInt("${stat.label}_B", def.bottom).coerceIn(t + 20, screenHeight)
            boxes[stat] = Rect(l, t, r, b)
        }

        val defPts = defaults.pointsBox
        val pl = prefs.getInt("PTS_L", defPts.left).coerceIn(0, screenWidth - 20)
        val pt = prefs.getInt("PTS_T", defPts.top).coerceIn(0, screenHeight - 20)
        val pr = prefs.getInt("PTS_R", defPts.right).coerceIn(pl + 20, screenWidth)
        val pb = prefs.getInt("PTS_B", defPts.bottom).coerceIn(pt + 20, screenHeight)

        return OverlayConfig(tapTarget, boxes, Rect(pl, pt, pr, pb))
    }

    companion object {
        private const val KEY_HAS_SAVED = "has_saved"
        private const val KEY_RND_X = "rnd_x"
        private const val KEY_RND_Y = "rnd_y"
    }
}
