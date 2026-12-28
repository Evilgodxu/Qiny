package io.github.qiny.player

import android.media.AudioAttributes
import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.core.engine.CoreEngineState
import io.github.qiny.core.engine.OutputParametersLoader
import io.github.qiny.core.engine.PcmOutputSink
import io.github.qiny.core.engine.TrackOpener

/**
 * Qiny 时间线上的一个媒体项。
 *
 * [mediaId] 在同一队列内应唯一，用于队列替换时跟随当前曲目；[sourceKey] 是传给数据源的地址键
 * （支持本地绝对路径、`file://`、`content://`、`http(s)://`，或由自定义 `TrackOpener` 解释的任意字符串）。
 */
data class QinyMediaItem(
    val mediaId: String,
    val sourceKey: String,
    val title: String? = null,
    val artist: String? = null,
)

/** 当前解码与输出流规格快照，用于界面信息展示 */
data class QinyAudioInfo(
    val decoderName: String,
    val sourceSampleRate: Int,
    val outputSampleRate: Int,
    val channelCount: Int,
    val sourceBitDepth: Int?,
    val outputBitDepth: Int,
    val outputEncoding: PcmEncoding,
    val formatLabel: String,
)

/** QinyPlayer 对外不可变状态快照（由 StateFlow 发布） */
data class QinyPlayerState(
    val playbackState: CoreEngineState = CoreEngineState.IDLE,
    val playWhenReady: Boolean = false,
    val isPlaying: Boolean = false,
    val queue: List<QinyMediaItem> = emptyList(),
    val currentIndex: Int = 0,
    val currentItem: QinyMediaItem? = null,
    val positionUs: Long = 0L,
    val durationUs: Long? = null,
    val repeatMode: io.github.qiny.core.engine.TimelineRepeatMode =
        io.github.qiny.core.engine.TimelineRepeatMode.OFF,
    val shuffleEnabled: Boolean = false,
    val volume: Float = 1f,
    /** 共享输出是否正由应用重采样对齐到主输出采样率（源率与主输出率不同且接入了解码重采样器） */
    val appResampling: Boolean = false,
    val lastError: Throwable? = null,
)

/**
 * QinyPlayer 配置。
 *
 * @param trackOpener 自定义轨道打开器；为 null 时使用内置 `ContainerTrackOpener`
 *   （10 种容器解复用 + 本地 / ContentResolver / HTTP Range 数据源）。
 * @param decoderPlugins 可插拔解码器插件，排在 Qiny 内置解码器之前；首个能接管该格式的插件生效。
 *   默认空表示只用平台内置解码器（`PlatformDecoderFactory`）；接自研无损核传 `qiny-native` 的
 *   `LosslessDecoderFactory`，接第三方解码器传自定义 `AudioDecoderPlugin`。
 * @param includeBuiltInDecoders 是否启用 Qiny 内置平台解码器（MediaCodec + 纯 Kotlin PCM/AIFF-C）；
 *   设为 false 时只使用 `decoderPlugins`，没有任何插件接管的格式会报告不支持。
 * @param sink 自定义 PCM 写出端（如 USB 独占、Oboe/AAudio 桥接）；为 null 时使用内置 AudioTrack 输出。
 * @param outputParametersLoader 每个条目首个样本写出前的参数（如 ReplayGain 线性增益），默认原样 1f。
 */
class QinyPlayerConfig(
    val trackOpener: TrackOpener? = null,
    val sink: PcmOutputSink? = null,
    val outputParametersLoader: OutputParametersLoader = OutputParametersLoader { io.github.qiny.core.engine.OutputParameters.UNITY },

    val decoderPlugins: List<io.github.qiny.core.codec.AudioDecoderPlugin> = emptyList(),
    val includeBuiltInDecoders: Boolean = true,
    val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build(),
    val audioSessionId: Int = 0,
    val preferLowLatency: Boolean = true,
    val fadeEnabled: Boolean = true,
    val pauseOnBecomingNoisy: Boolean = true,
    val handleWakeLock: Boolean = true,
    val initialVolume: Float = 1f,
    /**
     * 共享输出重采样器工厂：源采样率与主输出混音采样率不同时，先用它搬到主输出率再交给 AudioTrack，
     * 不再由 AudioFlinger 重采样。`qiny-native` 的 `NativePcmResamplerFactory` 可直接传入；
     * 为 null（默认，不引入原生库时）保持直通交系统处理。
     */
    val sharedResamplerFactory: io.github.qiny.core.resample.PcmResamplerFactory? = null,
) {
    init {
        require(initialVolume.isFinite() && initialVolume >= 0f) { "初始音量非法：$initialVolume" }
    }
}
