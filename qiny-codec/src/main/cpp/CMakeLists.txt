cmake_minimum_required(VERSION 3.22.1...4.4)
project(qiny_native LANGUAGES CXX)

# 无损解码核与重采样核共用一颗 so，避免重复链接静态 libc++ 的固定开销。
# 不含第三方 FDK 与任何有损自研核：有损格式在 :qiny-player 中由系统 MediaCodec 补齐。
add_library(qiny_codec SHARED
        qiny_codec/jni_bridge.cpp
        qiny_codec/codec_common/PcmWriter.cpp
        qiny_codec/alac/AlacDecoderCore.cpp
        qiny_codec/ape/ApeDecoderCore.cpp
        qiny_codec/flac/FlacDecoderCore.cpp
        qiny_codec/pcm/PcmDecoderCore.cpp
        qiny_codec/resample/ResamplerCore.cpp)

# outline atomics 仅在 ARM 架构存在，x86_64 模拟器构建不能带该编译选项
if(ANDROID_ABI MATCHES "^arm")
    set(QINY_ARCH_OPTS -mno-outline-atomics)
else()
    set(QINY_ARCH_OPTS "")
endif()

target_compile_options(qiny_codec PRIVATE
        -Wall -Wextra -Os -Qn
        ${QINY_ARCH_OPTS}
        -fno-exceptions -fno-rtti
        -fno-unwind-tables -fno-asynchronous-unwind-tables
        -fwrapv
        $<$<CONFIG:Debug>:-O2>)

target_compile_features(qiny_codec PRIVATE cxx_std_23)
set_target_properties(qiny_codec PROPERTIES
        CXX_EXTENSIONS OFF
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN ON)

target_link_options(qiny_codec PRIVATE
        LINKER:--as-needed
        LINKER:--gc-sections
        LINKER:--exclude-libs,ALL
        "$<$<NOT:$<CONFIG:Debug>>:LINKER:-s>"
        LINKER:--version-script=${CMAKE_CURRENT_SOURCE_DIR}/qiny_codec/export.map)

set_target_properties(qiny_codec PROPERTIES INTERPROCEDURAL_OPTIMIZATION TRUE)

# 热循环与重采样卷积对优化档位敏感：逐文件给收益最高的档位，其余保持 -Os 控体积
set_source_files_properties(
        qiny_codec/flac/FlacDecoderCore.cpp
        qiny_codec/ape/ApeDecoderCore.cpp
        PROPERTIES COMPILE_OPTIONS "-O2")
set_source_files_properties(qiny_codec/resample/ResamplerCore.cpp PROPERTIES COMPILE_OPTIONS "-O3")
