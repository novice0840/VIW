package dev.viw.server.net

import dev.viw.server.world.PlayerLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketSession

// 플레이어 한 명에게 보내지 못하고 밀려 있을 수 있는 메시지 수. 대부분이 청크(16KB)라
// 꽉 차면 약 64MB다. 이보다 밀리면 받는 쪽이 따라오지 못하는 것으로 보고 연결을 끊는다.
private const val OUTBOX_CAPACITY = 4096

/**
 * WebSocket 세션 하나로 메시지를 보내는 PlayerLink 구현
 *
 * 월드 코루틴은 send를 불러 outbox에 넣기만 하고 바로 돌아간다. 실제 소켓 쓰기는 플레이어마다 하나씩 있는
 * 전송 코루틴이 순서대로 한다. 이렇게 나누는 이유는 두 가지다.
 *
 * 1. 소켓 쓰기는 기다릴 수 있다 (받는 쪽 네트워크가 느리면 TCP 버퍼가 차서 멈춘다). 월드 코루틴이
 *    직접 쓰면 느린 플레이어 한 명 때문에 월드의 모든 플레이어가 멈춘다.
 * 2. WebSocketSession.sendMessage는 여러 스레드가 동시에 부르면 안 된다. 전송을 코루틴 하나로 모으면
 *    동시에 부를 일이 없다.
 */
class SessionLink(
    private val session: WebSocketSession,
    scope: CoroutineScope,
) : PlayerLink {
    private val log = LoggerFactory.getLogger(javaClass)
    private val outbox = Channel<ByteArray>(OUTBOX_CAPACITY)

    init {
        // sendMessage는 스레드를 붙잡고 기다리는(blocking) 호출이다. Dispatchers.IO는 이런 호출을 위해
        // 스레드를 넉넉히 두는 풀이라, 기다리는 동안 월드 코루틴이 도는 Default 풀을 차지하지 않는다.
        scope.launch(Dispatchers.IO + CoroutineName("send-${session.id}")) {
            try {
                for (message in outbox) session.sendMessage(BinaryMessage(message))
            } catch (e: CancellationException) {
                // CancellationException은 IllegalStateException의 하위 클래스라 아래 catch에 잡힌다.
                // 취소는 실패가 아니라 정상 종료 신호이므로 삼키지 않고 다시 던진다.
                throw e
            } catch (e: Exception) {
                // 연결이 이미 끊겼거나 쓰기에 실패했다. 남은 메시지를 버리고 끝낸다.
                log.debug("세션 {}로 보내지 못했다: {}", session.id, e.message)
                outbox.cancel()
            }
        }
    }

    override fun send(message: ByteArray) {
        val result = outbox.trySend(message)
        // 닫힌 채널에 넣으려던 건 이미 끊긴 연결이라 무시한다. 가득 찬 건 받는 쪽이 너무 느린 것이다.
        if (result.isFailure && !result.isClosed) {
            log.warn("세션 {}의 전송 대기열이 가득 차서 연결을 끊는다", session.id)
            disconnect("전송 대기열이 가득 찼다")
        }
    }

    override fun disconnect(reason: String) {
        close()
        // 닫힘 사유는 125바이트 제어 프레임에 들어가야 해서 짧은 문장만 쓴다 (UTF-8 한글은 글자당 3바이트).
        runCatching { session.close(CloseStatus.POLICY_VIOLATION.withReason(reason)) }
    }

    /** 남은 메시지를 버리고 전송 코루틴을 끝낸다. 연결이 끊긴 뒤에 부른다. */
    fun close() {
        outbox.cancel()
    }
}
