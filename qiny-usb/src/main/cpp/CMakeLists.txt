cmake_minimum_required(VERSION 3.22.1...4.4)
project(qiny_usb_native LANGUAGES CXX)

# USB 独占等时输出核：直接走 usbfs URB/ioctl，仅使用 NDK sysroot 自带的 linux/usbdevice_fs.h 等平台头。
add_library(qiny_usb SHARED
        qiny_usb/UsbIsoStream.cpp
        qiny_usb/jni_bridge.cpp)

# outline atomics 仅在 ARM 架构存在，x86_64 模拟器构建不能带该编译选项
if(ANDROID_ABI MATCHES "^arm")
    set(QINY_USB_ARCH_OPTS -mno-outline-atomics)
else()
    set(QINY_USB_ARCH_OPTS "")
endif()

target_compile_options(qiny_usb PRIVATE
        -Wall -Wextra -O1 -Qn
        ${QINY_USB_ARCH_OPTS}
        -fno-exceptions -fno-rtti
        -fno-unwind-tables -fno-asynchronous-unwind-tables)

target_compile_features(qiny_usb PRIVATE cxx_std_23)
set_target_properties(qiny_usb PROPERTIES
        CXX_EXTENSIONS OFF
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN ON)

target_link_options(qiny_usb PRIVATE
        LINKER:--as-needed
        LINKER:--gc-sections
        LINKER:--exclude-libs,ALL
        "$<$<NOT:$<CONFIG:Debug>>:LINKER:-s>"
        LINKER:--version-script=${CMAKE_CURRENT_SOURCE_DIR}/qiny_usb/export.map)
