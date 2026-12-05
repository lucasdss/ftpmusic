package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.MediaItem
import com.google.android.gms.cast.MediaQueueItem
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CastQueueCommandExecutorTest {
    private val converted = mockk<MediaQueueItem>()
    private val executor = CastQueueCommandExecutor(toQueueItem = { converted })

    @Test
    fun `add inserts before known receiver item`() {
        val receiver = FakeReceiver(setOf(10))

        executor.execute(CastQueueAction.Add(item("added"), 10), receiver)

        assertEquals(listOf("insert:10"), receiver.calls)
    }

    @Test
    fun `add uses insert converter not load converter`() {
        val loadItem = mockk<MediaQueueItem>(name = "load")
        val insertItem = mockk<MediaQueueItem>(name = "insert")
        val exec = CastQueueCommandExecutor(
            toQueueItem = { loadItem },
            toInsertQueueItem = { insertItem },
        )
        val receiver = FakeReceiver(emptySet())

        exec.execute(CastQueueAction.Add(item("added")), receiver)

        assertEquals(listOf(insertItem), receiver.insertedItems)
        assertEquals(listOf("insert:${MediaQueueItem.INVALID_ITEM_ID}"), receiver.calls)
    }

    @Test
    fun `remove and move resolve via receiverItemId customData map`() {
        val receiver = object : FakeReceiver(setOf(500, 501)) {
            override fun receiverItemId(entryId: Int): Int? = when (entryId) {
                42 -> 500
                43 -> 501
                else -> super.receiverItemId(entryId)
            }
        }

        executor.execute(CastQueueAction.Remove(42), receiver)
        executor.execute(CastQueueAction.Move(43, 42), receiver)

        assertEquals(listOf("remove:500", "move:501:500"), receiver.calls)
    }

    @Test
    fun `missing add destination appends`() {
        val receiver = FakeReceiver(emptySet())

        executor.execute(CastQueueAction.Add(item("added"), 99), receiver)

        assertEquals(listOf("insert:${MediaQueueItem.INVALID_ITEM_ID}"), receiver.calls)
    }

    @Test
    fun `addAll inserts once with all items`() {
        val receiver = FakeReceiver(setOf(10))
        val items = listOf(item("a"), item("b"), item("c"))

        executor.execute(CastQueueAction.AddAll(items, 10), receiver)

        assertEquals(listOf("insertAll:3:10"), receiver.calls)
        assertEquals(3, receiver.convertedItems.size)
    }

    @Test
    fun `addAll empty is no-op`() {
        val receiver = FakeReceiver(setOf(1))
        executor.execute(CastQueueAction.AddAll(emptyList()), receiver)
        assertTrue(receiver.calls.isEmpty())
    }

    @Test
    fun `castQueueActionDiag uses stable tokens`() {
        assertEquals("Add", castQueueActionDiag(CastQueueAction.Add(item("x"))))
        assertEquals(
            "AddAll count=2",
            castQueueActionDiag(CastQueueAction.AddAll(listOf(item("a"), item("b")))),
        )
        assertEquals("RemoveAll count=2", castQueueActionDiag(CastQueueAction.RemoveAll(listOf(1, 2))))
        assertEquals("Remove", castQueueActionDiag(CastQueueAction.Remove(1)))
        assertEquals("JumpTo", castQueueActionDiag(CastQueueAction.JumpTo(1)))
        assertEquals(
            "ClearAndPlay count=1",
            castQueueActionDiag(CastQueueAction.ClearAndPlay(listOf(item("a")))),
        )
    }

    @Test
    fun `remove and jump ignore items absent from receiver`() {
        val receiver = FakeReceiver(setOf(7))

        executor.execute(CastQueueAction.Remove(99), receiver)
        executor.execute(CastQueueAction.JumpTo(99), receiver)
        executor.execute(CastQueueAction.Remove(7), receiver)
        executor.execute(CastQueueAction.JumpTo(7), receiver)

        assertEquals(listOf("remove:7", "jump:7:0"), receiver.calls)
    }

    @Test
    fun `removeAll batches existing ids in one call`() {
        val receiver = FakeReceiver(setOf(1, 2, 3))

        executor.execute(CastQueueAction.RemoveAll(listOf(3, 1, 99)), receiver)

        assertEquals(listOf("removeAll:3,1"), receiver.calls)
    }

    @Test
    fun `removeAll with no receiver ids is a no-op`() {
        val receiver = FakeReceiver(setOf(1))

        executor.execute(CastQueueAction.RemoveAll(listOf(98, 99)), receiver)

        assertTrue(receiver.calls.isEmpty())
    }

    @Test
    fun `removeThenAddAll removes then inserts in one execute`() {
        val receiver = FakeReceiver(setOf(1, 2, 3))
        val items = listOf(item("a"), item("b"))

        executor.execute(
            CastQueueAction.RemoveThenAddAll(listOf(1, 99), items),
            receiver,
        )

        assertEquals(listOf("removeAll:1", "insertAll:2:${MediaQueueItem.INVALID_ITEM_ID}"), receiver.calls)
        assertEquals(2, receiver.convertedItems.size)
    }

    @Test
    fun `removeThenAddAll with no receiver ids still inserts`() {
        val receiver = FakeReceiver(setOf(1))
        val items = listOf(item("a"))

        executor.execute(
            CastQueueAction.RemoveThenAddAll(listOf(98, 99), items),
            receiver,
        )

        assertEquals(listOf("insertAll:1:${MediaQueueItem.INVALID_ITEM_ID}"), receiver.calls)
    }

    @Test
    fun `castQueueActionDiag covers RemoveThenAddAll`() {
        assertEquals(
            "RemoveThenAddAll remove=2 add=1",
            castQueueActionDiag(CastQueueAction.RemoveThenAddAll(listOf(1, 2), listOf(item("a")))),
        )
    }

    @Test
    fun `move uses receiver insert-before ID and end sentinel`() {
        val receiver = FakeReceiver(setOf(3, 5))

        executor.execute(CastQueueAction.Move(99, 5), receiver)
        executor.execute(CastQueueAction.Move(3, 5), receiver)
        executor.execute(CastQueueAction.Move(3, null), receiver)

        assertEquals(
            listOf("move:3:5", "move:3:${MediaQueueItem.INVALID_ITEM_ID}"),
            receiver.calls,
        )
    }

    @Test
    fun `dup track ids are distinct entry ids`() {
        val receiver = FakeReceiver(setOf(1, 2))
        executor.execute(CastQueueAction.Remove(2), receiver)
        assertEquals(listOf("remove:2"), receiver.calls)
    }

    @Test
    fun `replacement prefers CastPlayer and falls back to queue load`() {
        val items = listOf(item("a"), item("b"))
        val playerReceiver = FakeReceiver(emptySet(), replaceThroughPlayer = true)
        val fallbackReceiver = FakeReceiver(emptySet(), replaceThroughPlayer = false)

        executor.execute(CastQueueAction.ClearAndPlay(emptyList()), playerReceiver)
        executor.execute(CastQueueAction.ClearAndPlay(items, 1, 500L), playerReceiver)
        executor.execute(CastQueueAction.ClearAndPlay(items, 1, 500L), fallbackReceiver)

        assertEquals(listOf("player:2:1:500"), playerReceiver.calls)
        assertEquals(listOf("player:2:1:500", "load:2:1:500"), fallbackReceiver.calls)
        assertTrue(playerReceiver.convertedItems.isEmpty())
        assertEquals(2, fallbackReceiver.convertedItems.size)
    }

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).build()

    private open class FakeReceiver(
        override val itemIds: Set<Int>,
        private val replaceThroughPlayer: Boolean = false,
    ) : CastQueueReceiver {
        val calls = mutableListOf<String>()
        val convertedItems = mutableListOf<MediaQueueItem>()
        val insertedItems = mutableListOf<MediaQueueItem>()

        override fun insert(item: MediaQueueItem, beforeItemId: Int) {
            insertedItems += item
            calls += "insert:$beforeItemId"
        }

        override fun insertAll(items: Array<MediaQueueItem>, beforeItemId: Int) {
            convertedItems += items
            calls += "insertAll:${items.size}:$beforeItemId"
        }

        override fun remove(itemId: Int) {
            calls += "remove:$itemId"
        }

        override fun removeAll(itemIds: IntArray) {
            calls += "removeAll:${itemIds.joinToString(",")}"
        }

        override fun move(itemId: Int, beforeItemId: Int) {
            calls += "move:$itemId:$beforeItemId"
        }

        override fun jumpTo(itemId: Int, positionMs: Long) {
            calls += "jump:$itemId:$positionMs"
        }

        override fun replaceThroughPlayer(items: List<MediaItem>, startIndex: Int, startPositionMs: Long): Boolean {
            calls += "player:${items.size}:$startIndex:$startPositionMs"
            return replaceThroughPlayer
        }

        override fun load(items: List<MediaQueueItem>, startIndex: Int, startPositionMs: Long) {
            convertedItems += items
            calls += "load:${items.size}:$startIndex:$startPositionMs"
        }
    }
}
