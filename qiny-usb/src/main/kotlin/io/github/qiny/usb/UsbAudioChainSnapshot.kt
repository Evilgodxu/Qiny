package io.github.qiny.usb

import io.github.qiny.core.codec.PcmEncoding
import io.github.qiny.player.output.AudioStreamSpec
import io.github.qiny.usb.model.UsbExclusiveDeviceInfo
import io.github.qiny.usb.pipeline.OutputRoute

/** 链路快照：原始/容器侧格式（来自容器头与解复用信息） */
data class UsbChainSourceInfo(
    val mediaId: String? = null,
    val sourceKey: String? = null,
    val formatLabel: String? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int? = null,
    val durationUs: Long? = null,
)

/** 链路快照：解码后交给写出端的 PCM 规格与现役解码器名 */
data class UsbChainDecodedInfo(
    val decoderName: String? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val encoding: PcmEncoding? = null,
    val channels: Int? = null,
)

/**
 * 链路快照：输出侧规格。
 * [trackSpec] 是写出端建轨/建流时实际请求的规格（独占模式即设备协商档位）；
 * [deviceSpec] 是换算到真实设备后的规格——共享模式经 AudioFlinger 混音，采样率换成平台混音速率；
 * 独占模式直写 USB 设备，二者一致。
 */
data class UsbChainOutputInfo(
    val trackSpec: AudioStreamSpec? = null,
    val deviceSpec: AudioStreamSpec? = null,
    val platformMixSampleRate: Int? = null,
    val encoding: PcmEncoding? = null,
    /** 解码 PCM 采样率与输出/设备采样率不一致，链路中存在重采样 */
    val resampled: Boolean = false,
)

/**
 * USB / 音频输出全链路只读快照：原始（源）→ 解码 → 输出 → 路由/设备/位完美 → 当前音量与策略结论。
 * 可由 [io.github.qiny.usb.pipeline.UsbAudioOutput.chainSnapshot] 订阅，或随时用 `queryAudioChain()` 主动取最新值。
 */
data class UsbAudioChainSnapshot(
    val source: UsbChainSourceInfo,
    val decoded: UsbChainDecodedInfo?,
    val output: UsbChainOutputInfo,
    val route: OutputRoute,
    val usbEnabled: Boolean,
    val usbState: UsbExclusiveState,
    val usbClaimed: Boolean,
    val deviceName: String?,
    val deviceInfo: UsbExclusiveDeviceInfo?,
    val bitPerfect: BitPerfectStatus,
    val volume: ExclusiveVolumeScale,
    val lastExclusiveFailure: String? = null,
) {
    /** 当前是否正由 USB 独占等时输出承接 */
    val usbExclusiveRoute: Boolean get() = route == OutputRoute.USB_EXCLUSIVE
}
