package io.github.qiny.core.util

/**
 * 尽力而为的收尾动作：关闭解码器、冲刷写出端等清理失败时不影响主流程，
 * 也不产生无人观察的异常结果。
 */
inline fun ignoreFailure(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
        // 收尾动作失败无需传播
    }
}
