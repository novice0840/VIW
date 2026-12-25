package dev.viw.server.net

import dev.viw.server.TestcontainersConfiguration
import dev.viw.server.world.BlockType
import jakarta.websocket.ContainerProvider
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.client.standard.StandardWebSocketClient
import org.springframework.web.socket.handler.BinaryWebSocketHandler
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/** 테스트용 WebSocket 클라이언트. 받은 메시지를 큐에 모은다. */
private class TestClient : BinaryWebSocketHandler() {
    val received = LinkedBlockingQueue<ByteArray>()
    val closed = CompletableFuture<CloseStatus>()
    lateinit var session: WebSocketSession

    override fun handleBinaryMessage(session: WebSocketSession, message: BinaryMessage) {
        val payload = message.payload
        received += ByteArray(payload.remaining()).also { payload.get(it) }
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        closed.complete(status)
    }

    fun send(bytes: ByteArray) = session.sendMessage(BinaryMessage(bytes))

    /** 다음으로 오는 type 메시지. 그 사이의 다른 메시지는 버린다. */
    fun next(type: Byte): ByteBuffer {
        while (true) {
            val message = checkNotNull(received.poll(5, TimeUnit.SECONDS)) { "5초 안에 0x%02x 메시지가 오지 않았다".format(type) }
            if (message[0] == type) return ByteBuffer.wrap(message, 1, message.size - 1)
        }
    }
}

// 테스트에서 클라이언트 쪽 메시지를 만드는 함수. 서버 코드에는 디코더만 있다.
private fun join(nickname: String, worldId: String): ByteArray {
    val n = nickname.toByteArray()
    val w = worldId.toByteArray()
    return ByteBuffer.allocate(1 + 2 + n.size + 2 + w.size)
        .put(ClientMessageType.JOIN).putShort(n.size.toShort()).put(n).putShort(w.size.toShort()).put(w).array()
}

private fun chunkRequest(cx: Int, cz: Int) =
    ByteBuffer.allocate(9).put(ClientMessageType.CHUNK_REQUEST).putInt(cx).putInt(cz).array()

private fun move(x: Double, y: Double, z: Double) =
    ByteBuffer.allocate(33).put(ClientMessageType.MOVE).putDouble(x).putDouble(y).putDouble(z).putFloat(0f).putFloat(0f).array()

private fun setBlock(x: Int, y: Int, z: Int, block: Byte) =
    ByteBuffer.allocate(14).put(ClientMessageType.SET_BLOCK).putInt(x).putInt(y).putInt(z).put(block).array()

/**
 * 실제 서버를 띄우고 WebSocket으로 접속해 보는 통합 테스트
 *
 * "탭 두 개로 같은 월드를 열어, 한쪽에서 바꾼 블록이 다른 쪽에 보인다"를 자동으로 확인한다.
 * RANDOM_PORT: 실제 Tomcat을 빈 포트에 띄운다. 기본값(MOCK)은 서블릿을 흉내만 내서 WebSocket 업그레이드가 안 된다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class)
class GameWebSocketTest {

    @LocalServerPort
    private var port: Int = 0

    private fun connect(): TestClient {
        // Tomcat WebSocket 클라이언트는 받는 바이너리 메시지를 기본 8KB까지만 받는다. 청크는 16KB가 넘는다.
        val container = ContainerProvider.getWebSocketContainer()
        container.defaultMaxBinaryMessageBufferSize = 64 * 1024
        val client = TestClient()
        client.session = StandardWebSocketClient(container).execute(client, "ws://localhost:$port/ws").get(5, TimeUnit.SECONDS)
        return client
    }

    @Test
    fun `한 플레이어가 바꾼 블록이 같은 월드의 다른 플레이어에게 보인다`() {
        val a = connect()
        val b = connect()
        a.send(join("a", "it-world"))
        b.send(join("b", "it-world"))
        // Welcome = [playerId i32][seed i32][스폰 f64 × 3]. 상대 위치로 읽어야 한다 — wrap(배열, 1, …)은
        // 읽기 위치만 1에서 시작할 뿐, getInt(index) 같은 절대 위치는 여전히 배열 맨 앞부터 센다.
        val seedA = a.next(ServerMessageType.WELCOME).run { getInt(); getInt() }
        val seedB = b.next(ServerMessageType.WELCOME).run { getInt(); getInt() }
        assertEquals(seedA, seedB, "같은 월드면 시드가 같다")

        a.send(chunkRequest(2, 2))
        b.send(chunkRequest(2, 2))
        a.next(ServerMessageType.CHUNK_DATA)
        b.next(ServerMessageType.CHUNK_DATA)

        // (33, 60, 33)은 청크 (2, 2) 안이고, 지형보다 높아 원래 공기다
        a.send(setBlock(33, 60, 33, BlockType.STONE))
        for (client in listOf(a, b)) {
            val update = client.next(ServerMessageType.BLOCK_UPDATE)
            assertEquals(listOf(33, 60, 33), listOf(update.getInt(), update.getInt(), update.getInt()))
            assertEquals(BlockType.STONE, update.get())
        }

        // a가 움직이면 b가 a의 위치를 받는다
        a.send(move(40.0, 30.0, 41.0))
        val state = b.next(ServerMessageType.PLAYER_STATE)
        state.getInt() // a의 id
        assertEquals(listOf(40.0, 30.0, 41.0), listOf(state.getDouble(), state.getDouble(), state.getDouble()))
    }

    @Test
    fun `월드에 들어오기 전에 보낸 메시지는 연결을 끊는다`() {
        val c = connect()
        c.send(chunkRequest(0, 0))
        assertEquals(CloseStatus.BAD_DATA.code, c.closed.get(5, TimeUnit.SECONDS).code)
    }

    @Test
    fun `이미 접속 중인 닉네임으로 들어오면 이유와 함께 연결을 끊는다`() {
        val a = connect()
        a.send(join("same", "dup-world"))
        a.next(ServerMessageType.WELCOME)

        val b = connect()
        b.send(join("same", "dup-world"))
        val status = b.closed.get(5, TimeUnit.SECONDS)
        assertEquals(CloseStatus.POLICY_VIOLATION.code, status.code)
        assertEquals("이미 접속 중인 닉네임이다", status.reason)
    }
}
