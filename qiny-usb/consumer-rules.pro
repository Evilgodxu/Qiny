# JNI 入口由 C++ 侧按符号名导出，R8 不得改写 UsbIsoNative 的类名与方法名
-keep class io.github.qiny.usb.UsbIsoNative { *; }
