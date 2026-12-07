package com.hpu.autoclicker.feature.quickclick.voice

import android.content.Context
import org.json.JSONObject

/**
 * 录音校准结果存储（基础词 → 触发阈值）。
 *
 * 独立 SharedPreferences 文件 `voice_calibration`，键 `voice_calibrated_thresholds`，
 * 值形如 `{"确认":0.18,"上":0.62,"点击":0.42}`，便于整体清除而不影响其他语音配置。
 */
object VoiceCalibrationStore {

    private const val PREFS = "voice_calibration"
    private const val KEY = "voice_calibrated_thresholds"

    /** 全部校准阈值；无记录或 JSON 损坏时返回空表 */
    fun thresholds(context: Context): Map<String, Float> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val word = keys.next()
                    val value = obj.optDouble(word, -1.0)
                    if (value > 0.0) put(word, value.toFloat())
                }
            }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun get(context: Context, word: String): Float? = thresholds(context)[word]

    fun set(context: Context, word: String, threshold: Float) {
        val obj = JSONObject()
        for ((k, v) in thresholds(context)) obj.put(k, v.toDouble())
        obj.put(word, threshold.toDouble())
        prefs(context).edit().putString(KEY, obj.toString()).apply()
    }

    /** 删除某个词的校准值（恢复默认阈值） */
    fun remove(context: Context, word: String) {
        val map = thresholds(context).toMutableMap()
        if (map.remove(word) == null) return
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v.toDouble())
        prefs(context).edit().putString(KEY, obj.toString()).apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
