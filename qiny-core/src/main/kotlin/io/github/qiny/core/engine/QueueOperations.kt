package io.github.qiny.core.engine

import kotlin.random.Random

/** 队列增删移动与随机排序的纯函数结果 */
data class QueueMutation<out T>(
    val entries: List<T>,
    val currentIndex: Int,
)

/**
 * 队列操作的纯函数实现：不触碰引擎状态，便于调用方预演与单元测试。
 * 所有下标参数越界时返回原顺序与钳制后的当前位置，不抛异常。
 */
object QueueOperations {

    fun <T> add(entries: List<T>, entry: T, index: Int = entries.size): QueueMutation<T> {
        val safeIndex = index.coerceIn(0, entries.size)
        val next = entries.toMutableList().apply { add(safeIndex, entry) }
        return QueueMutation(next, 0.coerceIn(0, (next.size - 1).coerceAtLeast(0)))
    }

    fun <T> removeAt(entries: List<T>, currentIndex: Int, removeIndex: Int): QueueMutation<T> {
        if (removeIndex !in entries.indices) {
            return QueueMutation(entries, currentIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0)))
        }
        val next = entries.toMutableList().apply { removeAt(removeIndex) }
        val nextCurrent = when {
            next.isEmpty() -> 0
            removeIndex < currentIndex -> currentIndex - 1
            removeIndex == currentIndex -> currentIndex.coerceAtMost(next.lastIndex)
            else -> currentIndex.coerceIn(0, next.lastIndex)
        }
        return QueueMutation(next, nextCurrent.coerceAtLeast(0))
    }

    fun <T> move(entries: List<T>, currentIndex: Int, fromIndex: Int, toIndex: Int): QueueMutation<T> {
        if (fromIndex !in entries.indices || toIndex !in entries.indices || fromIndex == toIndex) {
            return QueueMutation(entries, currentIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0)))
        }
        val next = entries.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        val nextCurrent = when (currentIndex) {
            fromIndex -> toIndex
            in (fromIndex + 1)..toIndex -> currentIndex - 1
            in toIndex until fromIndex -> currentIndex + 1
            else -> currentIndex
        }
        return QueueMutation(next, nextCurrent)
    }

    /** 保留当前项在原下标不动，其余项做 Fisher-Yates 洗牌 */
    fun <T> shuffleOthers(
        entries: List<T>,
        currentIndex: Int,
        random: Random = Random.Default,
    ): List<T> {
        if (entries.size <= 2) return entries
        val fixed = currentIndex.coerceIn(0, entries.lastIndex)
        val rest = entries.filterIndexed { index, _ -> index != fixed }.toMutableList()
        for (i in rest.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = rest[i]
            rest[i] = rest[j]
            rest[j] = tmp
        }
        val out = ArrayList<T>(entries.size)
        var restIndex = 0
        for (i in entries.indices) {
            if (i == fixed) out += entries[i] else out += rest[restIndex++]
        }
        return out
    }
}
