package io.github.qiny.core.engine

import io.github.qiny.core.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * 核心输出端：AudioTrack 或独占输出由适配层实现。
 * [write] 非阻塞，按 [pcm] 当前 position 起写入并推进 position，返回接受的字节数（0 表示暂不可写）。
 * [gain] 为本块要施加的线性增益，由门控从已提交参数取来。
 */
interface PcmOutputSink {
    fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding)

    fun write(pcm: ByteBuffer, gain: Float): Int

    fun play()

    fun pause()

    fun flush()

    /**
     * 在正在出声的缓冲上启动淡出，返回需要等待的毫秒数；0 表示当前不能渐变（外部独占输出或尚未出声）。
     * 调用后输出继续出声，等待斜坡走完再由调用方停轨或冲刷。
     */
    fun beginFadeOut(durationMs: Int): Int = 0

    /** 在尚未出声的输出上武装一次淡入；正在出声时不打断，无输出时留给建轨后的下一次武装 */
    fun armFadeIn(durationMs: Int) = Unit

    /** 清掉残余渐变并立即恢复常音量 */
    fun clearFade() = Unit

    /** 已播放到的设备侧位置（微秒） */
    fun positionUs(): Long = 0L

    /** 已交给 sink 但尚未被 AudioTrack 消费完的帧数，按最近一次 configure 的输入采样率计；默认 0 供简单实现与测试使用 */
    fun bufferedFrames(): Long = 0L

    /** 本条数据已全部写入，输出端排空剩余缓冲后停轨 */
    fun markEndOfStream() = Unit

    /** 是否仍有已写出而未播出的数据 */
    fun hasPendingData(): Boolean = false

    fun close()
}

/**
 * 可在播放中换路的输出端：独占开关或设备状态变化时由引擎线程调用 [refreshRoute]，
 * 用上次配置把输出换到当前应走的路，返回是否真的换了路。
 * 换路后新输出位置从零开始，是否重新定位由调用方决定。
 */
interface ReroutableOutputSink : PcmOutputSink {
    fun refreshRoute(): Boolean

    /**
     * 接管设备：在同一趟里先停住当前输出、执行 [claim] 取设备，再改走应走的路，返回是否真的换了路。
     * 当前输出须在取设备前停住：取设备会解绑内核驱动，仍在播的平台轨道会被系统改道到别的输出继续出声。
     * 默认实现只负责取设备与刷新路由，可换路的实现应覆写停住旧输出的部分。
     */
    fun takeover(claim: () -> Unit): Boolean {
        claim()
        return refreshRoute()
    }

    /**
     * 当前是否由外部独占路由接管（如 USB DAC 独占输出），或刚刚离开独占路由。
     * 宿主据此忽略 `ACTION_AUDIO_BECOMING_NOISY`：独占设备拔出由换路逻辑自动退回共享输出继续播放，
     * 不应被当成耳机拔出而暂停。默认 false（普通共享输出仍按耳机拔出暂停处理）。
     */
    fun isExternalRouteActive(): Boolean = false

    /**
     * 当前是否由外部路由自己承担音量（如 USB 独占下的硬件音量或独占自持音量）。
     * 返回 true 时，播放器外层的应用音量装饰器不再叠乘 `volumeProvider`，
     * 避免与独占音量双重衰减或破坏硬件直通位完美；默认 false。
     */
    fun isExternalVolumeControlActive(): Boolean = false
}

