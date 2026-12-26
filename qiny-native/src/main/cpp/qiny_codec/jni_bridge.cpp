// Qiny（轻音）自研无损解码与重采样库的 JNI 桥：只做参数搬运与句柄转换。
//
// 句柄即解码器对象的指针，由 Kotlin 侧持有；destroy 之后句柄立即失效，
// 调用方必须在同一处保证不会再使用它。
// 多格式扩展方式：新增一个解码器类，加一组入口或按格式分派，Kotlin 侧共用同一份状态码表。
//
// 有损核（MP3 / Opus / AAC）受 ECHOTIDE_LOSSY_CODECS 控制：关闭时这一组入口整块不编，
// 平台 MediaCodec 顶上；Kotlin 侧先问 lossyCodecsBuilt 再决定要不要走自研核。
#include <jni.h>

#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <new>

#include "codec_common/CodecStatus.h"
#include "codec_common/MsbBitReader.h"
#include "codec_common/PcmWriter.h"
#include "alac/AlacDecoderCore.h"
#include "ape/ApeDecoderCore.h"
#include "flac/FlacDecoderCore.h"
#include "pcm/PcmDecoderCore.h"
#include "resample/ResamplerCore.h"

namespace {

template <typename T>
T* fromHandle(jlong handle) {
    return reinterpret_cast<T*>(handle);
}


/**
 * 在 malloc 的存储上就地构造。
 * 不用全局 operator new：那会把 libc++ 的 new/delete、terminate 与异常表整套拖进包里。
 */
template <typename T, typename... Args>
T* AllocDecoder(Args&&... args) {
    void* storage = std::malloc(sizeof(T));
    if (storage == nullptr) return nullptr;
    return new (storage) T(args...);
}

template <typename T>
void FreeDecoder(T* decoder) {
    if (decoder == nullptr) return;
    decoder->~T();
    std::free(decoder);
}

/**
 * 把一个 Java 字节数组的片段拷进本线程的复用缓冲：解码核要连续内存，Java 数组不保证可直取。
 * 缓冲按见过的最大帧长增长后不再回收，同一线程上的各格式共用。
 * 尾部补零是 MsbBitReader 的取位窗口约定：窗口最多越过数据末尾 kPadding 字节。
 */
uint8_t* CopyToScratch(JNIEnv* env, jbyteArray data, jint offset, jint length,
                       bool zeroPadding = true) {
    static thread_local uint8_t* scratch = nullptr;
    static thread_local int32_t capacity = 0;
    const int32_t padding = zeroPadding ? qiny::MsbBitReader::kPadding : 0;
    const int32_t needed = length + padding;
    if (needed > capacity) {
        std::free(scratch);
        scratch = static_cast<uint8_t*>(std::malloc(static_cast<size_t>(needed)));
        capacity = scratch == nullptr ? 0 : needed;
        if (scratch == nullptr) return nullptr;
    }
    env->GetByteArrayRegion(data, offset, length, reinterpret_cast<jbyte*>(scratch));
    if (padding > 0) {
        std::memset(scratch + length, 0, static_cast<size_t>(padding));
    }
    return scratch;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_createAlac(
        JNIEnv* env, jobject thiz, jint frameLength, jint bitDepth, jint pb, jint mb, jint kb,
        jint channelCount) {
    (void) env;
    (void) thiz;
    qiny::AlacConfig config;
    config.frameLength = frameLength;
    config.bitDepth = bitDepth;
    config.pb = pb;
    config.mb = mb;
    config.kb = kb;
    config.channelCount = channelCount;
    return reinterpret_cast<jlong>(AllocDecoder<qiny::AlacDecoderCore>(config));
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_decodeAlac(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::AlacDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    if (length <= 0) return qiny::kEmptyFrame;
    // 直接写入解码核的帧缓冲，免去一次中转拷贝
    env->GetByteArrayRegion(data, 0, length,
                            reinterpret_cast<jbyte*>(decoder->writableInput(length)));
    return decoder->decodeInput(length);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_writePcmAlac(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::AlacDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return qiny::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return qiny::kOutputTooSmall;

    const auto pcmEncoding = static_cast<qiny::PcmEncoding>(encoding);
    const int32_t channelCount = decoder->channelCount();
    const int32_t byteCount = qiny::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return qiny::kOutputTooSmall;
    qiny::WritePcm(decoder->channels(), samples, channelCount, decoder->bitDepth(),
                       pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_destroyAlac(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<qiny::AlacDecoderCore>(handle));
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_createFlac(
        JNIEnv* env, jobject thiz, jint sampleRate, jint channelCount, jint bitsPerSample,
        jint maxBlockSize) {
    (void) env;
    (void) thiz;
    qiny::FlacConfig config;
    config.sampleRate = sampleRate;
    config.channelCount = channelCount;
    config.bitsPerSample = bitsPerSample;
    config.maxBlockSize = maxBlockSize;
    return reinterpret_cast<jlong>(AllocDecoder<qiny::FlacDecoderCore>(config));
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_decodeFlac(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::FlacDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    if (length <= 0 || offset < 0) return qiny::kEmptyFrame;
    // 帧头要校验 CRC-8，需要连续内存，故先拷到本线程的复用缓冲
    const uint8_t* frame = CopyToScratch(env, data, offset, length);
    if (frame == nullptr) return qiny::kOutputTooSmall;
    return decoder->decode(frame, length);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_decodeFlacResynced(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::FlacDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    if (length <= 0 || offset < 0) return qiny::kEmptyFrame;
    const uint8_t* window = CopyToScratch(env, data, offset, length);
    if (window == nullptr) return qiny::kOutputTooSmall;
    return decoder->decodeResynced(window, length, 0);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_flacSkippedBytes(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* decoder = fromHandle<qiny::FlacDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    return decoder->skippedBytes();
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_flacPrepareSilence(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* decoder = fromHandle<qiny::FlacDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    return decoder->prepareSilence();
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_flacConsumedBytes(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* decoder = fromHandle<qiny::FlacDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    return decoder->consumedBytes();
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_writePcmFlac(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::FlacDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return qiny::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return qiny::kOutputTooSmall;
    const auto pcmEncoding = static_cast<qiny::PcmEncoding>(encoding);
    const int32_t channelCount = decoder->channelCount();
    const int32_t byteCount = qiny::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return qiny::kOutputTooSmall;
    qiny::WritePcm(decoder->channels(), samples, channelCount, decoder->bitDepth(),
                       pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_destroyFlac(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<qiny::FlacDecoderCore>(handle));
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_createApe(
        JNIEnv* env, jobject thiz, jint fileVersion, jint programVersion,
        jint compressionLevel, jint formatFlags, jint sampleRate, jint channelCount,
        jint bitsPerSample, jint maxBlockSize) {
    (void) env;
    (void) thiz;
    qiny::ApeConfig config{};
    config.fileVersion = fileVersion;
    config.programVersion = programVersion;
    config.compressionLevel = compressionLevel;
    config.formatFlags = formatFlags;
    config.sampleRate = sampleRate;
    config.channelCount = channelCount;
    config.bitsPerSample = bitsPerSample;
    config.maxBlockSize = maxBlockSize;
    auto* decoder = AllocDecoder<qiny::ApeDecoderCore>(config);
    if (decoder == nullptr) return 0;
    if (!decoder->isValid()) {
        FreeDecoder(decoder);
        return 0;
    }
    return reinterpret_cast<jlong>(decoder);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_decodeApe(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length,
        jint skipBytes, jint frameBlocks) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::ApeDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    if (length <= 0 || offset < 0) return qiny::kEmptyFrame;
    const uint8_t* frame = CopyToScratch(env, data, offset, length);
    if (frame == nullptr) return qiny::kOutputTooSmall;
    return decoder->decode(frame, length, frameBlocks, skipBytes);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_writePcmApe(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::ApeDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return qiny::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return qiny::kOutputTooSmall;
    const auto pcmEncoding = static_cast<qiny::PcmEncoding>(encoding);
    const int32_t channelCount = decoder->channelCount();
    const int32_t byteCount = qiny::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return qiny::kOutputTooSmall;
    qiny::WritePcm(decoder->channels(), samples, channelCount, decoder->bitDepth(),
                       pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_destroyApe(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<qiny::ApeDecoderCore>(handle));
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_createPcmCore(
        JNIEnv* env, jobject thiz, jint sourceFormat, jint channelCount) {
    (void) env;
    (void) thiz;
    return reinterpret_cast<jlong>(qiny::PcmDecoderCore::create(sourceFormat, channelCount));
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_decodePcmCore(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::PcmDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    if (length <= 0) return decoder->clear();
    if (data == nullptr || env->GetArrayLength(data) < length) return qiny::kHeaderOutOfRange;
    if (decoder->isLinear()) {
        const int32_t usable = decoder->usableInputBytes(length);
        if (usable <= 0) return decoder->clear();
        uint8_t* input = decoder->writableInput(usable);
        if (input == nullptr) return qiny::kOutputTooSmall;
        env->GetByteArrayRegion(data, 0, usable, reinterpret_cast<jbyte*>(input));
        return decoder->decodeInput(usable);
    }
    const uint8_t* packed = CopyToScratch(env, data, 0, length);
    if (packed == nullptr) return qiny::kOutputTooSmall;
    return decoder->decodeCompressed(packed, length);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_writePcmCore(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<qiny::PcmDecoderCore>(handle);
    if (decoder == nullptr) return qiny::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return 0;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return qiny::kOutputTooSmall;
    const auto pcmEncoding = static_cast<qiny::PcmEncoding>(encoding);
    const int32_t byteCount = qiny::PcmFrameByteCount(samples, decoder->channelCount(),
                                                          pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return qiny::kOutputTooSmall;
    decoder->writePcm(pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_qiny_nativecodec_NativeCodec_destroyPcmCore(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<qiny::PcmDecoderCore>(handle));
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_qiny_nativecodec_resample_NativeResampler_create(
        JNIEnv* env, jobject thiz, jdoubleArray coefficients, jint phases, jint taps,
        jint sourceStep, jint channels) {
    (void) thiz;
    if (coefficients == nullptr || phases <= 0 || taps <= 0 || sourceStep <= 0 || channels <= 0) {
        return 0;
    }
    const jsize length = env->GetArrayLength(coefficients);
    if (length != phases * taps) return 0;
    auto* table = static_cast<double*>(std::malloc(sizeof(double) * static_cast<size_t>(length)));
    if (table == nullptr) return 0;
    env->GetDoubleArrayRegion(coefficients, 0, length, table);
    auto* core = AllocDecoder<qiny::ResamplerCore>(table, phases, taps, sourceStep, channels);
    std::free(table);
    return reinterpret_cast<jlong>(core);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_resample_NativeResampler_process(
        JNIEnv* env, jobject thiz, jlong handle, jobject input, jint inputOffset, jint frames,
        jint encoding, jobject output, jint maxFrames) {
    (void) thiz;
    auto* core = fromHandle<qiny::ResamplerCore>(handle);
    if (core == nullptr) return qiny::ResamplerCore::kStatusInvalidHandle;
    const auto* inputAddress = static_cast<const uint8_t*>(env->GetDirectBufferAddress(input));
    auto* outputAddress = static_cast<double*>(env->GetDirectBufferAddress(output));
    if (inputAddress == nullptr || outputAddress == nullptr) {
        return qiny::ResamplerCore::kStatusInvalidBuffer;
    }
    const jlong outputCapacity = env->GetDirectBufferCapacity(output);
    if (outputCapacity < static_cast<jlong>(maxFrames) * core->channelCount() * 8) {
        return qiny::ResamplerCore::kStatusInvalidBuffer;
    }
    return core->process(inputAddress, inputOffset, frames, encoding, outputAddress, maxFrames);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_qiny_nativecodec_resample_NativeResampler_drain(
        JNIEnv* env, jobject thiz, jlong handle, jobject output, jint maxFrames) {
    (void) thiz;
    auto* core = fromHandle<qiny::ResamplerCore>(handle);
    if (core == nullptr) return qiny::ResamplerCore::kStatusInvalidHandle;
    auto* outputAddress = static_cast<double*>(env->GetDirectBufferAddress(output));
    if (outputAddress == nullptr) return qiny::ResamplerCore::kStatusInvalidBuffer;
    const jlong outputCapacity = env->GetDirectBufferCapacity(output);
    if (outputCapacity < static_cast<jlong>(maxFrames) * core->channelCount() * 8) {
        return qiny::ResamplerCore::kStatusInvalidBuffer;
    }
    return core->drain(outputAddress, maxFrames);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_qiny_nativecodec_resample_NativeResampler_reset(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* core = fromHandle<qiny::ResamplerCore>(handle);
    if (core != nullptr) core->reset();
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_qiny_nativecodec_resample_NativeResampler_destroy(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<qiny::ResamplerCore>(handle));
}
