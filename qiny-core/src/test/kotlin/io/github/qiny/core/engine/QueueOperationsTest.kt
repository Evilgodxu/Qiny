package io.github.qiny.core.engine

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueOperationsTest {

    private fun items(count: Int): List<TimelineEntry> =
        (0 until count).map { TimelineEntry("id$it", "source://$it") }

    @Test
    fun `删除当前项之前的条目时当前位置前移且不改变当前曲目`() {
        val base = items(5)
        val result = QueueOperations.removeAt(base, currentIndex = 3, removeIndex = 1)
        assertEquals(listOf("id0", "id2", "id3", "id4"), result.entries.map { it.mediaId })
        assertEquals(2, result.currentIndex)
        assertEquals("id3", result.entries[result.currentIndex].mediaId)
    }

    @Test
    fun `删除当前项时保持下标并跟随新落位`() {
        val result = QueueOperations.removeAt(items(4), currentIndex = 1, removeIndex = 1)
        assertEquals(listOf("id0", "id2", "id3"), result.entries.map { it.mediaId })
        assertEquals(1, result.currentIndex)
        assertEquals("id2", result.entries[result.currentIndex].mediaId)

        val tail = QueueOperations.removeAt(items(3), currentIndex = 2, removeIndex = 2)
        assertEquals(1, tail.currentIndex)
        assertEquals("id1", tail.entries[tail.currentIndex].mediaId)
    }

    @Test
    fun `移动条目后当前曲目身份保持不变`() {
        val base = items(5)
        val forward = QueueOperations.move(base, currentIndex = 1, fromIndex = 1, toIndex = 3)
        assertEquals(listOf("id0", "id2", "id3", "id1", "id4"), forward.entries.map { it.mediaId })
        assertEquals("id1", forward.entries[forward.currentIndex].mediaId)

        val backward = QueueOperations.move(base, currentIndex = 1, fromIndex = 3, toIndex = 0)
        assertEquals("id1", backward.entries[backward.currentIndex].mediaId)
    }

    @Test
    fun `越界增删移动不抛异常`() {
        val base = items(3)
        assertEquals(3, QueueOperations.removeAt(base, 0, 9).entries.size)
        assertEquals(3, QueueOperations.move(base, 0, 0, 9).entries.size)
        val added = QueueOperations.add(base, TimelineEntry("new", "s"), index = 99)
        assertEquals(4, added.entries.size)
        assertEquals("new", added.entries.last().mediaId)
    }

    @Test
    fun `随机排序固定当前项且结果可复现`() {
        val base = items(8)
        val shuffledA = QueueOperations.shuffleOthers(base, currentIndex = 3, random = Random(42))
        val shuffledB = QueueOperations.shuffleOthers(base, currentIndex = 3, random = Random(42))
        assertEquals(shuffledA, shuffledB)
        assertEquals(base[3], shuffledA[3])
        assertEquals(base.toSet(), shuffledA.toSet())
    }

    @Test
    fun `不足三项或空队列的随机排序保持原样`() {
        val empty = emptyList<TimelineEntry>()
        assertEquals(empty, QueueOperations.shuffleOthers(empty, 0, Random(1)))
        val pair = items(2)
        assertEquals(pair, QueueOperations.shuffleOthers(pair, 1, Random(1)))
    }
}
