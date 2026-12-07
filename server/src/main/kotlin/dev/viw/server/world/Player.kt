package dev.viw.server.world

/**
 * 월드가 플레이어에게 메시지를 보내는 통로
 *
 * WorldActor는 WebSocket을 모르고 이 인터페이스만 안다. 실제 구현은 net 패키지의 SessionLink이고,
 * 테스트에서는 받은 메시지를 모아 두는 가짜로 바꿔 끼운다.
 *
 * 두 함수 모두 월드 코루틴 안에서 불리므로 **기다리면 안 된다**. 여기서 소켓 쓰기를 기다리면
 * 느린 플레이어 한 명 때문에 월드 전체가 멈춘다.
 */
interface PlayerLink {
    fun send(message: ByteArray)

    fun disconnect(reason: String)
}

/**
 * 접속한 플레이어. 연결(세션)마다 하나 만들어지고 바뀌지 않는다.
 *
 * 월드 안에서 바뀌는 플레이어 상태(받아 간 청크 등)는 여기가 아니라 WorldActor 안에 둔다.
 * 이 객체는 여러 스레드(WebSocket 스레드, 월드 코루틴)가 함께 보므로 불변으로 둔다.
 */
class Player(
    val id: Int,
    val nickname: String,
    val link: PlayerLink,
)
