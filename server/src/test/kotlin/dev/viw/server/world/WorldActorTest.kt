package dev.viw.server.world

import dev.viw.server.net.MessageType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** 받은 메시지를 모아 두는 가짜 연결 */
private class FakeLink : PlayerLink {
    val messages: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())

    override fun send(message: ByteArray) {
        messages += message
    }

    override fun disconnect(reason: String) {}

    fun ofType(type: Byte): List<ByteArray> = synchronized(messages) { messages.filter { it[0] == type } }

    /** 받은 BlockUpdate를 "x,y,z=block" 문자열로 */
    fun blockUpdates(): List<String> = ofType(MessageType.BLOCK_UPDATE).map {
        val buf = ByteBuffer.wrap(it, 1, it.size - 1)
        "${buf.getInt()},${buf.getInt()},${buf.getInt()}=${buf.get()}"
    }
}

private fun player(id: Int) = Player(id, "p$id", FakeLink())

private val Player.fake get() = link as FakeLink

/**
 * 대부분의 테스트는 runTest의 가상 시간 위에서 돈다. 월드 코루틴과 청크 생성 코루틴이 모두 테스트 스케줄러에서
 * 돌아서, runCurrent()를 부르면 쌓인 명령이 전부 처리된다. 실제 스레드가 없으니 결과가 매번 같다.
 *
 * advanceUntilIdle()이 아니라 runCurrent()를 쓴다. advanceUntilIdle()은 backgroundScope의 작업만 남으면
 * 멈춘다 — 월드 루프처럼 끝나지 않는 백그라운드 코루틴 때문에 테스트가 영원히 돌지 않게 하려는 설계다.
 * runCurrent()는 지금 시각에 실행할 수 있는 작업을 백그라운드 것까지 모두 돌린다.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WorldActorTest {

    private fun TestScope.world(seed: Int = 42) =
        // backgroundScope: 테스트가 끝나면 알아서 취소되는 범위. 끝나지 않는 월드 루프를 여기에 띄운다.
        // generator를 비워 두면 청크 생성도 테스트 스케줄러에서 돈다.
        WorldActor("test", seed, backgroundScope, generator = EmptyCoroutineContext)

    @Test
    fun `들어오면 시드와 땅 위의 스폰 위치를 알려 준다`() = runTest {
        val world = world(seed = 42)
        val p = player(1)
        world.join(p)
        runCurrent()

        val welcome = ByteBuffer.wrap(p.fake.ofType(MessageType.WELCOME).single(), 1, 4 + 4 + 8 * 3)
        assertEquals(1, welcome.getInt())
        assertEquals(42, welcome.getInt())
        val x = welcome.getDouble()
        val y = welcome.getDouble().toInt()
        val z = welcome.getDouble()
        assertEquals(32.5, x)
        assertEquals(32.5, z)
        // 발밑은 블록이고 발 높이는 비어 있다
        assertNotEquals(BlockType.AIR, world.blockAt(32, y - 1, 32))
        assertEquals(BlockType.AIR, world.blockAt(32, y, 32))
    }

    @Test
    fun `요청한 청크는 시드로 생성한 것과 같은 바이트로 온다`() = runTest {
        val world = world(seed = 7)
        val p = player(1)
        world.join(p)
        world.requestChunk(p, -3, 5)
        runCurrent()

        val data = p.fake.ofType(MessageType.CHUNK_DATA).single()
        val buf = ByteBuffer.wrap(data)
        buf.get()
        assertEquals(-3, buf.getInt())
        assertEquals(5, buf.getInt())
        val chunkBytes = ByteArray(buf.remaining()).also { buf.get(it) }
        assertContentEquals(encodeChunk(Chunk.generate(-3, 5, Noise(7)).blocks), chunkBytes)
    }

    @Test
    fun `블록 변경은 그 청크를 받아 간 플레이어에게만 알린다`() = runTest {
        val world = world()
        val (a, b, c) = listOf(player(1), player(2), player(3))
        listOf(a, b, c).forEach(world::join)
        world.requestChunk(a, 0, 0)
        world.requestChunk(b, 0, 0)
        world.requestChunk(c, 5, 5) // 다른 청크만 받아 감
        runCurrent()

        world.setBlock(a, 3, 40, 4, BlockType.STONE)
        runCurrent()

        // 요청한 본인도 알림을 받아야 화면이 바뀐다 (클라이언트는 미리 바꾸지 않는다)
        assertEquals(listOf("3,40,4=${BlockType.STONE}"), a.fake.blockUpdates())
        assertEquals(listOf("3,40,4=${BlockType.STONE}"), b.fake.blockUpdates())
        assertEquals(emptyList(), c.fake.blockUpdates())
        assertEquals(BlockType.STONE, world.blockAt(3, 40, 4))
    }

    @Test
    fun `음수 좌표의 블록은 음수 청크에 들어간다`() = runTest {
        val world = world()
        val p = player(1)
        world.join(p)
        world.requestChunk(p, -1, -1)
        runCurrent()

        // x = -1은 청크 -1의 lx = 15다. `/`와 `%`를 쓰면 청크 0, lx = -1이 돼 거절되거나 엉뚱한 칸이 바뀐다.
        world.setBlock(p, -1, 60, -16, BlockType.WOOD)
        runCurrent()

        assertEquals(listOf("-1,60,-16=${BlockType.WOOD}"), p.fake.blockUpdates())
        assertEquals(BlockType.WOOD, world.blockAt(-1, 60, -16))
    }

    @Test
    fun `잘못된 블록 변경은 반영하지 않고 아무에게도 알리지 않는다`() = runTest {
        val world = world()
        val p = player(1)
        world.join(p)
        world.requestChunk(p, 0, 0)
        runCurrent()
        val floor = world.blockAt(1, 0, 1)

        world.setBlock(p, 1, 0, 1, BlockType.AIR) // 바닥 파괴
        world.setBlock(p, 1, 64, 1, BlockType.STONE) // 월드 높이 밖
        world.setBlock(p, 1, 40, 1, 99) // 없는 블록 번호
        world.setBlock(p, 100, 40, 100, BlockType.STONE) // 받아 가지 않은 청크
        runCurrent()

        assertEquals(emptyList(), p.fake.blockUpdates())
        assertEquals(floor, world.blockAt(1, 0, 1))
    }

    @Test
    fun `이미 같은 블록이면 알리지 않는다`() = runTest {
        val world = world()
        val p = player(1)
        world.join(p)
        world.requestChunk(p, 0, 0)
        runCurrent()

        world.setBlock(p, 1, 62, 1, BlockType.AIR) // 이 높이는 지형·나무보다 높아 원래 AIR다
        runCurrent()

        assertEquals(emptyList(), p.fake.blockUpdates())
    }

    @Test
    fun `나간 플레이어에게는 더 알리지 않는다`() = runTest {
        val world = world()
        val (a, b) = listOf(player(1), player(2))
        listOf(a, b).forEach(world::join)
        world.requestChunk(a, 0, 0)
        world.requestChunk(b, 0, 0)
        runCurrent()

        world.leave(b)
        world.setBlock(a, 3, 40, 4, BlockType.STONE)
        runCurrent()

        assertEquals(1, a.fake.blockUpdates().size)
        assertEquals(emptyList(), b.fake.blockUpdates())
    }

    @Test
    fun `같은 청크를 여러 명이 동시에 요청해도 모두 받는다`() = runTest {
        val world = world()
        val players = (1..5).map(::player)
        players.forEach(world::join)
        // 첫 요청이 생성을 시작하고, 나머지는 생성이 끝나기를 기다린다
        players.forEach { world.requestChunk(it, 9, 9) }
        runCurrent()

        players.forEach { assertEquals(1, it.fake.ofType(MessageType.CHUNK_DATA).size) }
    }

    /**
     * 액터가 잠금 없이 순서를 보장하는지 실제 스레드로 확인한다
     *
     * 두 스레드가 같은 블록을 동시에 계속 바꾼다. 처리 순서는 실행마다 다르지만, 두 플레이어가 받은 알림의
     * 순서는 항상 같아야 하고, 월드의 최종 블록은 마지막 알림과 같아야 한다.
     */
    @Test
    fun `동시에 같은 블록을 바꿔도 모두가 같은 순서로 알림을 받는다`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val world = WorldActor("race", 1, scope)
            val (a, b) = listOf(player(1), player(2))
            listOf(a, b).forEach(world::join)
            world.requestChunk(a, 0, 0)
            world.requestChunk(b, 0, 0)
            withTimeout(5_000) {
                while (a.fake.ofType(MessageType.CHUNK_DATA).isEmpty() || b.fake.ofType(MessageType.CHUNK_DATA).isEmpty()) {
                    delay(10)
                }
            }

            val threads = listOf(a to BlockType.DIRT, b to BlockType.STONE).map { (p, block) ->
                thread {
                    repeat(1000) { i -> world.setBlock(p, 3, 40, 4, if (i % 2 == 0) block else BlockType.AIR) }
                }
            }
            threads.forEach { it.join() }
            // blockAt은 앞서 넣은 명령이 모두 처리된 뒤에 답한다 → 이 시점엔 알림도 다 보내졌다
            val last = world.blockAt(3, 40, 4)

            val seenByA = a.fake.blockUpdates()
            assertTrue(seenByA.isNotEmpty())
            assertEquals(seenByA, b.fake.blockUpdates())
            assertEquals("3,40,4=$last", seenByA.last())
        } finally {
            scope.cancel()
        }
    }
}
