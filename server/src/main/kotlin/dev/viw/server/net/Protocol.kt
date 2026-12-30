package dev.viw.server.net

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets

// 클라이언트와 주고받는 바이너리 메시지. client/src/protocol.ts와 바이트 하나까지 같아야 한다.
//
// 메시지 하나 = WebSocket 바이너리 메시지 하나 = [타입 1바이트][내용]
// TCP는 바이트 스트림이라 send 단위가 받는 쪽에서 붙거나 잘린다. WebSocket은 그 위에 길이를 담은
// 프레임을 얹어 보낸 단위 그대로 메시지를 넘겨주므로, 우리 프로토콜은 길이 헤더 없이 메시지 끝이 곧 끝이다.
// 큰 메시지는 여러 프레임으로 쪼개질 수 있지만, 브라우저와 BinaryWebSocketHandler
// (supportsPartialMessages 기본 false) 모두 조각을 합친 완성된 메시지를 넘겨준다.
//
// 내용의 숫자는 빅엔디언이다. Java ByteBuffer와 JS DataView 모두 기본이 빅엔디언이라
// 양쪽 다 따로 설정하지 않아도 맞는다.
// - i32: 4바이트 부호 있는 정수 / f32·f64: 4·8바이트 IEEE 754 / u8·u16: 부호 없는 1·2바이트
// - 문자열: [UTF-8 바이트 길이 u16][UTF-8 바이트]. 길이는 글자 수가 아니라 바이트 수다.
// - 포즈: [발 위치 x, y, z f64][yaw f32][pitch f32] = 32바이트
//   위치는 큰 좌표에서도 정밀해야 해서 f64, 각도는 화면에 그릴 용도라 f32면 충분하다.
// - 플레이어 정보: [id i32][닉네임 문자열][포즈]

// 메시지 타입 바이트. 방향마다 객체를 나눠 쓰는 곳에서 누가 보내는 메시지인지 이름으로 드러나게 한다.
// 값의 범위도 방향마다 나눠 두었다 — 바이트를 덤프해 볼 때 누가 보냈는지 바로 보인다.

/** 클라이언트 → 서버 (0x01–0x7f) */
object ClientMessageType {
    const val JOIN: Byte = 0x01
    const val CHUNK_REQUEST: Byte = 0x02
    const val SET_BLOCK: Byte = 0x03
    const val MOVE: Byte = 0x04
}

/** 서버 → 클라이언트 (0x81–0xff) */
object ServerMessageType {
    // Kotlin Byte는 -128–127이라 0x81 같은 값은 toByte()로 넘쳐 들어가게 해야 한다 (비트는 같다).
    const val WELCOME: Byte = 0x81.toByte()
    const val CHUNK_DATA: Byte = 0x82.toByte()
    const val BLOCK_UPDATE: Byte = 0x83.toByte()
    const val PLAYER_JOIN: Byte = 0x84.toByte()
    const val PLAYER_LEAVE: Byte = 0x85.toByte()
    const val PLAYER_STATE: Byte = 0x86.toByte()
}

/** 플레이어가 서 있는 곳과 보는 방향. x, y, z는 발 위치다. */
data class Pose(val x: Double, val y: Double, val z: Double, val yaw: Float, val pitch: Float) {
    /** NaN이나 무한대가 섞이면 다른 클라이언트의 화면 계산이 통째로 망가진다. 중계하기 전에 거른다. */
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite() && yaw.isFinite() && pitch.isFinite()
}

/** 다른 플레이어에게 알리는 플레이어 한 명의 정보 */
data class PlayerInfo(val id: Int, val nickname: String, val pose: Pose)

private const val POSE_SIZE = 8 * 3 + 4 * 2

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

    /** 내 위치와 시선. 움직일 때 초당 최대 20번 보낸다. */
    data class Move(val pose: Pose) : ClientMessage
}

fun decodeClientMessage(payload: ByteBuffer): ClientMessage {
    // 받은 버퍼를 직접 읽으면 position이 움직인다. duplicate는 내용은 공유하고 읽기 위치만 따로 둔다.
    val buf = payload.duplicate().order(ByteOrder.BIG_ENDIAN)
    val message = try {
        when (val type = buf.get()) {
            ClientMessageType.JOIN -> ClientMessage.Join(buf.getString(), buf.getString())
            ClientMessageType.CHUNK_REQUEST -> ClientMessage.ChunkRequest(buf.getInt(), buf.getInt())
            ClientMessageType.SET_BLOCK -> ClientMessage.SetBlock(buf.getInt(), buf.getInt(), buf.getInt(), buf.get())
            ClientMessageType.MOVE -> ClientMessage.Move(buf.getPose())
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
    /**
     * [playerId i32][seed i32][포즈][다른 플레이어 수 u16][플레이어 정보 …]
     *
     * @param pose 이 플레이어가 시작할 발 위치와 시선. 저장된 자리가 있으면 그곳, 처음이면 스폰 기둥 위다.
     * @param others 이미 이 월드에 있는 다른 플레이어들. 뒤에 들어오는 플레이어는 PlayerJoin으로 알린다.
     */
    fun welcome(playerId: Int, seed: Int, pose: Pose, others: List<PlayerInfo>): ByteArray {
        // 닉네임 길이가 저마다 달라 크기를 미리 알 수 없다. 문자열을 먼저 인코딩해 둔 뒤 크기를 센다.
        val infos = others.map { it to it.nickname.toByteArray(StandardCharsets.UTF_8) }
        val size = 1 + 4 + 4 + POSE_SIZE + 2 + infos.sumOf { (_, name) -> playerInfoSize(name) }
        val buf = ByteBuffer.allocate(size)
            .put(ServerMessageType.WELCOME)
            .putInt(playerId)
            .putInt(seed)
            .putPose(pose)
            .putShort(others.size.toShort())
        for ((info, name) in infos) buf.putPlayerInfo(info, name)
        return buf.array()
    }

    fun playerJoin(info: PlayerInfo): ByteArray {
        val name = info.nickname.toByteArray(StandardCharsets.UTF_8)
        return ByteBuffer.allocate(1 + playerInfoSize(name))
            .put(ServerMessageType.PLAYER_JOIN)
            .putPlayerInfo(info, name)
            .array()
    }

    fun playerLeave(id: Int): ByteArray =
        ByteBuffer.allocate(1 + 4).put(ServerMessageType.PLAYER_LEAVE).putInt(id).array()

    fun playerState(id: Int, pose: Pose): ByteArray =
        ByteBuffer.allocate(1 + 4 + POSE_SIZE)
            .put(ServerMessageType.PLAYER_STATE)
            .putInt(id)
            .putPose(pose)
            .array()

    /** @param chunkBytes encodeChunk가 만든 바이트. 메시지의 나머지 전부가 청크다. */
    fun chunkData(cx: Int, cz: Int, chunkBytes: ByteArray): ByteArray =
        ByteBuffer.allocate(1 + 4 + 4 + chunkBytes.size)
            .put(ServerMessageType.CHUNK_DATA)
            .putInt(cx)
            .putInt(cz)
            .put(chunkBytes)
            .array()

    fun blockUpdate(x: Int, y: Int, z: Int, block: Byte): ByteArray =
        ByteBuffer.allocate(1 + 4 * 3 + 1)
            .put(ServerMessageType.BLOCK_UPDATE)
            .putInt(x)
            .putInt(y)
            .putInt(z)
            .put(block)
            .array()
}

private fun playerInfoSize(nicknameUtf8: ByteArray) = 4 + 2 + nicknameUtf8.size + POSE_SIZE

private fun ByteBuffer.putPlayerInfo(info: PlayerInfo, nicknameUtf8: ByteArray): ByteBuffer =
    putInt(info.id)
        .putShort(nicknameUtf8.size.toShort())
        .put(nicknameUtf8)
        .putPose(info.pose)

private fun ByteBuffer.putPose(pose: Pose): ByteBuffer =
    putDouble(pose.x).putDouble(pose.y).putDouble(pose.z).putFloat(pose.yaw).putFloat(pose.pitch)

// Kotlin은 인자를 왼쪽부터 차례로 계산한다고 보장한다. 그래서 읽는 순서가 바이트 순서와 같다.
private fun ByteBuffer.getPose() = Pose(double, double, double, float, float)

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
