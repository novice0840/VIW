package dev.viw.server.net

import dev.viw.server.world.Player
import dev.viw.server.world.WorldActor
import dev.viw.server.world.WorldRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.BinaryWebSocketHandler
import java.util.concurrent.atomic.AtomicInteger

const val MAX_NICKNAME_LENGTH = 16
const val MAX_WORLD_ID_LENGTH = 64

private const val CONNECTION_ATTRIBUTE = "viw.connection"

/**
 * /ws로 들어오는 WebSocket 연결을 받아, 메시지를 해석해 월드에 넘기는 핸들러
 *
 * 싱글톤 빈 하나가 모든 연결을 처리한다. 그래서 연결별 상태는 필드가 아니라 세션 속성(session.attributes)에 둔다.
 * 콜백은 Tomcat의 여러 스레드에서 동시에 불리지만, 같은 세션의 메시지는 한 번에 하나씩 순서대로 온다.
 *
 * 이 클래스는 월드 상태를 직접 건드리지 않는다. 메시지를 검사하고 WorldActor에 명령을 넣기만 한다.
 * BinaryWebSocketHandler를 상속했으므로 텍스트 메시지가 오면 스프링이 연결을 끊는다.
 */
@Component
class GameWebSocketHandler(private val worlds: WorldRegistry) : BinaryWebSocketHandler() {
    private val log = LoggerFactory.getLogger(javaClass)
    // 여러 스레드가 동시에 접속을 받으므로 평범한 Int++는 같은 번호를 두 번 줄 수 있다.
    private val nextPlayerId = AtomicInteger(1)

    /** 연결 하나의 상태. Join 전에는 joined가 null이다. */
    private class Connection(val link: SessionLink) {
        // 메시지 처리 스레드가 쓰고, 연결 종료 콜백(다른 스레드일 수 있다)이 읽는다. @Volatile로 최신 값을 보게 한다.
        @Volatile
        var joined: Joined? = null
    }

    private class Joined(val world: WorldActor, val player: Player)

    override fun afterConnectionEstablished(session: WebSocketSession) {
        session.attributes[CONNECTION_ATTRIBUTE] = Connection(SessionLink(session, worlds.scope))
    }

    override fun handleBinaryMessage(session: WebSocketSession, message: BinaryMessage) {
        val connection = session.attributes[CONNECTION_ATTRIBUTE] as Connection
        try {
            handle(connection, decodeClientMessage(message.payload))
        } catch (e: ProtocolException) {
            // 형식이 틀린 메시지를 보내는 클라이언트와는 대화를 이어 갈 수 없다. 버전이 다르거나 버그다.
            log.warn("세션 {}가 규칙에 맞지 않는 메시지를 보내 연결을 끊는다: {}", session.id, e.message)
            connection.link.close()
            session.close(CloseStatus.BAD_DATA.withReason("잘못된 메시지"))
        }
    }

    private fun handle(connection: Connection, message: ClientMessage) {
        when (message) {
            is ClientMessage.Join -> join(connection, message)
            is ClientMessage.ChunkRequest -> {
                val (world, player) = requireJoined(connection)
                world.requestChunk(player, message.cx, message.cz)
            }
            is ClientMessage.SetBlock -> {
                val (world, player) = requireJoined(connection)
                world.setBlock(player, message.x, message.y, message.z, message.block)
            }
            is ClientMessage.Move -> {
                val (world, player) = requireJoined(connection)
                world.move(player, message.pose)
            }
        }
    }

    private fun join(connection: Connection, message: ClientMessage.Join) {
        if (connection.joined != null) throw ProtocolException("이미 월드에 들어와 있다")
        val nickname = message.nickname.trim()
        if (nickname.isEmpty() || nickname.length > MAX_NICKNAME_LENGTH) {
            throw ProtocolException("닉네임은 1–${MAX_NICKNAME_LENGTH}자여야 한다")
        }
        if (message.worldId.isEmpty() || message.worldId.length > MAX_WORLD_ID_LENGTH) {
            throw ProtocolException("월드 id는 1–${MAX_WORLD_ID_LENGTH}자여야 한다")
        }

        val world = try {
            worlds.get(message.worldId)
        } catch (e: Exception) {
            // DB에 접속하지 못하는 등 서버 쪽 문제다. 클라이언트 잘못이 아니므로 ProtocolException으로 다루지 않는다.
            log.error("월드 {}를 열지 못했다", message.worldId, e)
            connection.link.disconnect("월드를 열지 못했다")
            return
        }
        val player = Player(nextPlayerId.getAndIncrement(), nickname, connection.link)
        // 월드에 Join 명령을 넣기 전에 joined를 정한다. 이 세션의 다음 메시지(청크 요청)는 이 줄 뒤에 처리되고,
        // 같은 월드 inbox에 Join 뒤로 들어가므로 월드는 항상 Join을 먼저 본다.
        connection.joined = Joined(world, player)
        world.join(player)
    }

    private fun requireJoined(connection: Connection): Pair<WorldActor, Player> {
        val joined = connection.joined ?: throw ProtocolException("월드에 들어오기 전에 보낸 메시지")
        return joined.world to joined.player
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        val connection = session.attributes[CONNECTION_ATTRIBUTE] as? Connection ?: return
        connection.link.close()
        connection.joined?.let { it.world.leave(it.player) }
    }
}
