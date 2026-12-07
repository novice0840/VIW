package dev.viw.server.net

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets

// 클라이언트와 주고받는 바이너리 메시지. client/src/protocol.ts와 바이트 하나까지 같아야 한다.
//
// 메시지 하나 = WebSocket 바이너리 프레임 하나 = [타입 1바이트][내용]
// WebSocket이 메시지 경계를 지켜 주므로(TCP와 달리) 길이 헤더 없이 프레임 끝이 곧 메시지 끝이다.
//
// 내용의 숫자는 빅엔디언이다. Java ByteBuffer와 JS DataView 모두 기본이 빅엔디언이라
// 양쪽 다 따로 설정하지 않아도 맞는다.
// - i32: 4바이트 부호 있는 정수 / f64: 8바이트 IEEE 754 / u8: 1바이트
// - 문자열: [UTF-8 바이트 길이 u16][UTF-8 바이트]. 길이는 글자 수가 아니라 바이트 수다.

object MessageType {
    // 클라이언트 → 서버 (0x01–0x7f)
    const val JOIN: Byte = 0x01
    const val CHUNK_REQUEST: Byte = 0x02
    const val SET_BLOCK: Byte = 0x03

    // 서버 → 클라이언트 (0x81–0xff). 방향마다 범위를 나눠 두면 바이트를 덤프해 볼 때 누가 보냈는지 바로 보인다.
    // Kotlin Byte는 -128–127이라 0x81 같은 값은 toByte()로 넘쳐 들어가게 해야 한다 (비트는 같다).
    const val WELCOME: Byte = 0x81.toByte()
    const val CHUNK_DATA: Byte = 0x82.toByte()
    const val BLOCK_UPDATE: Byte = 0x83.toByte()
}

/** 규칙에 맞지 않는 메시지. 이걸 보낸 연결은 끊는다. */
class ProtocolException(message: String) : RuntimeException(message)

/**
 * 클라이언트가 보내는 메시지
 *
 * sealed interface라 구현이 이 파일 안의 세 가지뿐이다. 그래서 when으로 나눌 때
 * else 없이도 컴파일러가 빠진 경우가 없는지 확인해 준다 — TS의 판별 유니온(discriminated union)과 같은 역할이다.
 */
sealed interface ClientMessage {
    /** 월드 입장. 연결 뒤 가장 먼저, 한 번만 보낸다. */
    data class Join(val nickname: String, val worldId: String) : ClientMessage

    data class ChunkRequest(val cx: Int, val cz: Int) : ClientMessage

    /** 블록 변경 요청. 반영 여부는 서버가 정하고, 반영되면 BlockUpdate로 알린다. */
    data class SetBlock(val x: Int, val y: Int, val z: Int, val block: Byte) : ClientMessage
}

fun decodeClientMessage(payload: ByteBuffer): ClientMessage {
    // 받은 버퍼를 직접 읽으면 position이 움직인다. duplicate는 내용은 공유하고 읽기 위치만 따로 둔다.
    val buf = payload.duplicate().order(ByteOrder.BIG_ENDIAN)
    val message = try {
        when (val type = buf.get()) {
            MessageType.JOIN -> ClientMessage.Join(buf.getString(), buf.getString())
            MessageType.CHUNK_REQUEST -> ClientMessage.ChunkRequest(buf.getInt(), buf.getInt())
            MessageType.SET_BLOCK -> ClientMessage.SetBlock(buf.getInt(), buf.getInt(), buf.getInt(), buf.get())
            else -> throw ProtocolException("알 수 없는 메시지 타입 0x%02x".format(type))
        }
    } catch (e: BufferUnderflowException) {
        throw ProtocolException("메시지가 중간에 끝났다")
    }
    // 남는 바이트가 있으면 양쪽이 서로 다른 형식을 쓰고 있다는 뜻이다. 조용히 넘어가지 않는다.
    if (buf.hasRemaining()) throw ProtocolException("메시지 끝에 ${buf.remaining()}바이트가 남았다")
    return message
}

/** 서버가 보내는 메시지를 바이트로 만드는 함수들 */
object ServerMessage {
    fun welcome(playerId: Int, seed: Int, spawnX: Double, spawnY: Double, spawnZ: Double): ByteArray =
        ByteBuffer.allocate(1 + 4 + 4 + 8 * 3)
            .put(MessageType.WELCOME)
            .putInt(playerId)
            .putInt(seed)
            .putDouble(spawnX)
            .putDouble(spawnY)
            .putDouble(spawnZ)
            .array()

    /** @param chunkBytes encodeChunk가 만든 바이트. 메시지의 나머지 전부가 청크다. */
    fun chunkData(cx: Int, cz: Int, chunkBytes: ByteArray): ByteArray =
        ByteBuffer.allocate(1 + 4 + 4 + chunkBytes.size)
            .put(MessageType.CHUNK_DATA)
            .putInt(cx)
            .putInt(cz)
            .put(chunkBytes)
            .array()

    fun blockUpdate(x: Int, y: Int, z: Int, block: Byte): ByteArray =
        ByteBuffer.allocate(1 + 4 * 3 + 1)
            .put(MessageType.BLOCK_UPDATE)
            .putInt(x)
            .putInt(y)
            .putInt(z)
            .put(block)
            .array()
}

private fun ByteBuffer.getString(): String {
    // short는 부호가 있어 32768 이상이 음수로 읽힌다. and 0xffff로 부호 없는 u16으로 되돌린다.
    val length = short.toInt() and 0xffff
    if (length > remaining()) throw ProtocolException("문자열 길이 ${length}바이트가 남은 메시지보다 길다")
    val raw = ByteArray(length)
    get(raw)
    return try {
        // String(raw, UTF_8)은 잘못된 바이트를 �로 바꿔 넘어간다. 디코더는 기본이 REPORT라 예외를 던진다.
        StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString()
    } catch (e: CharacterCodingException) {
        throw ProtocolException("문자열이 올바른 UTF-8이 아니다")
    }
}
