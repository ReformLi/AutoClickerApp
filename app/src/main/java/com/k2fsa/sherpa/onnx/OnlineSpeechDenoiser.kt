// Copyright (c)  2026  Xiaomi Corporation
package com.k2fsa.sherpa.onnx

import android.content.res.AssetManager

/**
 * sherpa-onnx 流式语音降噪 API（精简 vendor）。
 *
 * 字段名与顺序必须与 libsherpa-onnx-jni.so 中的 JNI 实现严格一致：
 * JNI 通过 GetFieldID 读取 config，缺字段会直接抛 NoSuchFieldError 并 abort。
 * 本项目只使用 GTCRN 模型，其余模型配置保留默认空实例（JNI 会读取但不能为 null）。
 */
data class OfflineSpeechDenoiserGtcrnModelConfig(
    var model: String = "",
)

data class OfflineSpeechDenoiserDpdfNetModelConfig(
    var model: String = "",
    var attenuationLimitDb: Float = 0f,
)

data class OfflineSpeechDenoiserVoxLockModelConfig(
    var enrollModel: String = "",
    var chunkModel: String = "",
    var voiceSample: String = "",
)

data class OfflineSpeechDenoiserModelConfig(
    var gtcrn: OfflineSpeechDenoiserGtcrnModelConfig = OfflineSpeechDenoiserGtcrnModelConfig(),
    var dpdfnet: OfflineSpeechDenoiserDpdfNetModelConfig = OfflineSpeechDenoiserDpdfNetModelConfig(),
    var voxlock: OfflineSpeechDenoiserVoxLockModelConfig = OfflineSpeechDenoiserVoxLockModelConfig(),
    var numThreads: Int = 1,
    var debug: Boolean = false,
    var provider: String = "cpu",
)

data class OnlineSpeechDenoiserConfig(
    var model: OfflineSpeechDenoiserModelConfig = OfflineSpeechDenoiserModelConfig(),
)

/** 一帧降噪结果；流式场景下首个分块可能为空 */
class DenoisedAudio(
    val samples: FloatArray,
    val sampleRate: Int,
) {
    fun save(filename: String) = saveImpl(filename, samples, sampleRate)

    private external fun saveImpl(filename: String, samples: FloatArray, sampleRate: Int): Boolean
}

class OnlineSpeechDenoiser(
    assetManager: AssetManager? = null,
    val config: OnlineSpeechDenoiserConfig,
) {
    private var ptr: Long

    init {
        ptr = if (assetManager != null) {
            newFromAsset(assetManager, config)
        } else {
            newFromFile(config)
        }
        require(ptr != 0L) {
            "Invalid OnlineSpeechDenoiserConfig: failed to create native OnlineSpeechDenoiser"
        }
    }

    /** 模型采样率（GTCRN 为 16000） */
    val sampleRate: Int get() = getSampleRate(ptr)

    /** 每次推理消费的样本数（流式帧移） */
    val frameShiftInSamples: Int get() = getFrameShiftInSamples(ptr)

    fun run(samples: FloatArray, sampleRate: Int = 16000): DenoisedAudio =
        run(ptr, samples, sampleRate)

    fun flush(): DenoisedAudio = flush(ptr)

    fun reset() = reset(ptr)

    protected fun finalize() {
        if (ptr != 0L) {
            delete(ptr)
            ptr = 0
        }
    }

    fun release() = finalize()

    private external fun newFromAsset(
        assetManager: AssetManager,
        config: OnlineSpeechDenoiserConfig,
    ): Long

    private external fun newFromFile(config: OnlineSpeechDenoiserConfig): Long
    private external fun getSampleRate(ptr: Long): Int
    private external fun getFrameShiftInSamples(ptr: Long): Int
    private external fun run(ptr: Long, samples: FloatArray, sampleRate: Int): DenoisedAudio
    private external fun flush(ptr: Long): DenoisedAudio
    private external fun reset(ptr: Long)
    private external fun delete(ptr: Long)

    companion object {
        init {
            System.loadLibrary("sherpa-onnx-jni")
        }
    }
}
