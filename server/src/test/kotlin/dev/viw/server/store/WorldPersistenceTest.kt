package dev.viw.server.store

import dev.viw.server.TestcontainersConfiguration
import dev.viw.server.net.Pose
import dev.viw.server.net.ServerMessageType
import dev.viw.server.world.BlockType
import dev.viw.server.world.Player
import dev.viw.server.world.PlayerLink
import dev.viw.server.world.WorldRegistry
import kotlinx.coroutines.runBlocking
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/** 받은 메시지를 큐에 모으는 가짜 연결 */
private class QueueLink : PlayerLink {
    private val received = LinkedBlockingQueue<ByteArray>()

    override fun send(message: ByteArray) {
        received += message
    }

    override fun disconnect(reason: String) {}

    /** 다음으로 오는 type 메시지의 내용(타입 바이트 뒤). 그 사이의 다른 메시지는 버린다. */
    fun next(type: Byte): ByteBuffer {
        while (true) {
            val message = checkNotNull(received.poll(5, TimeUnit.SECONDS)) { "5초 안에 0x%02x 메시지가 오지 않았다".format(type) }
            if (message[0] == type) return ByteBuffer.wrap(message, 1, message.size - 1)
        }
    }
}

/**
 * "서버를 다시 시작해도 바꾼 블록과 플레이어 위치가 남아 있다"를 실제 MySQL로 확인한다
 *
 * 서버 재시작은 WorldRegistry를 두 번 만드는 것으로 흉내 낸다. 첫 번째를 destroy()하면 스프링이 종료될 때처럼
 * 남은 변경을 저장하고 멈춘다. 두 번째는 메모리가 빈 상태에서 같은 DB로 월드를 다시 연다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration::class)
class WorldPersistenceTest(@Autowired private val store: JdbcWorldStore) {

    @Test
    fun `서버를 다시 시작해도 바꾼 블록과 플레이어 위치가 남아 있다`(): Unit = runBlocking {
        val before = WorldRegistry(store)
        val world = before.get("restart-world")
        val link = QueueLink()
        val steve = Player(1, "steve", link)
        world.join(steve)
        link.next(ServerMessageType.WELCOME)
        world.requestChunk(steve, 2, 2)
        link.next(ServerMessageType.CHUNK_DATA)
        // (33, 60, 33)은 청크 (2, 2) 안이고, 지형보다 높아 원래 공기다
        world.setBlock(steve, 33, 60, 33, BlockType.STONE)
        world.move(steve, Pose(40.0, 30.0, 41.0, 1.5f, -0.25f))
        world.leave(steve)
        before.destroy()

        val after = WorldRegistry(store)
        try {
            val reopened = after.get("restart-world")
            assertEquals(world.seed, reopened.seed)

            val link2 = QueueLink()
            val steveAgain = Player(2, "steve", link2)
            reopened.join(steveAgain)
            val welcome = link2.next(ServerMessageType.WELCOME)
            welcome.getInt() // playerId
            welcome.getInt() // seed
            val pose = Pose(welcome.double, welcome.double, welcome.double, welcome.float, welcome.float)
            assertEquals(Pose(40.0, 30.0, 41.0, 1.5f, -0.25f), pose)

            reopened.requestChunk(steveAgain, 2, 2)
            link2.next(ServerMessageType.CHUNK_DATA)
            assertEquals(BlockType.STONE, reopened.blockAt(33, 60, 33))
        } finally {
            after.destroy()
        }
    }
}
