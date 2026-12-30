package dev.viw.server.net

import java.nio.ByteBuffer
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 메시지 바이트 배치 검사
 *
 * 아래 16진수 문자열은 client/src/protocol.test.ts에도 똑같이 있다. 한쪽에서 바이트 배치를 바꾸면
 * 그쪽 테스트가 깨지고, 양쪽을 함께 고쳐야 통과한다 — 두 언어가 같은 명세를 보게 하는 장치다.
 */
class ProtocolTest {

    private companion object {
        // 1.5 = 0x3ff8…, 20.0 = 0x4034…, -2.5 = 0xc004… (f64) / 0.5 = 0x3f000000, -0.25 = 0xbe800000 (f32)
        val POSE = Pose(1.5, 20.0, -2.5, 0.5f, -0.25f)
        const val POSE_HEX = "3ff8000000000000 4034000000000000 c004000000000000 3f000000 be800000"
        val INFO = PlayerInfo(3, "가", POSE)
        const val INFO_HEX = "00000003 0003 eab080 $POSE_HEX"
    }

    private fun hex(text: String): ByteArray = HexFormat.of().parseHex(text.replace(" ", ""))

    private fun decode(text: String) = decodeClientMessage(ByteBuffer.wrap(hex(text)))

    @Test
    fun `Join의 문자열 길이는 글자 수가 아니라 UTF-8 바이트 수다`() {
        // "가"는 한 글자지만 UTF-8로 EA B0 80 세 바이트다. JS string.length(1)를 길이로 쓰면 여기서 어긋난다.
        assertEquals(ClientMessage.Join("가", "w"), decode("01 0003 eab080 0001 77"))
    }

    @Test
    fun `청크 요청과 블록 변경의 좌표는 빅엔디언 i32다`() {
        assertEquals(ClientMessage.ChunkRequest(-1, 2), decode("02 ffffffff 00000002"))
        assertEquals(ClientMessage.SetBlock(-17, 5, 300, 3), decode("03 ffffffef 00000005 0000012c 03"))
    }

    @Test
    fun `Move는 발 위치 f64 세 개와 각도 f32 두 개다`() {
        assertEquals(ClientMessage.Move(POSE), decode("04 $POSE_HEX"))
    }

    @Test
    fun `서버 메시지 바이트`() {
        fun hexOf(bytes: ByteArray) = HexFormat.of().formatHex(bytes)
        fun clean(text: String) = text.replace(" ", "")

        // 32.5 = 0x4040400000000000, 21.0 = 0x4035000000000000 (IEEE 754 double)
        // 1.5 = 0x3fc00000, -0.5 = 0xbf000000 (IEEE 754 float). 끝의 0000은 다른 플레이어 수(u16)다.
        val start = Pose(32.5, 21.0, 32.5, 1.5f, -0.5f)
        val startHex = "4040400000000000 4035000000000000 4040400000000000 3fc00000 bf000000"
        assertEquals(
            clean("81 00000007 fffffffe $startHex 0000"),
            hexOf(ServerMessage.welcome(7, -2, start, emptyList())),
        )
        assertEquals(
            clean("81 00000007 fffffffe $startHex 0001 $INFO_HEX"),
            hexOf(ServerMessage.welcome(7, -2, start, listOf(INFO))),
        )
        assertEquals(clean("84 $INFO_HEX"), hexOf(ServerMessage.playerJoin(INFO)))
        assertEquals("8500000003", hexOf(ServerMessage.playerLeave(3)))
        assertEquals(clean("86 00000003 $POSE_HEX"), hexOf(ServerMessage.playerState(3, POSE)))
        assertEquals(
            "82 00000001 ffffffff 010203".replace(" ", ""),
            HexFormat.of().formatHex(ServerMessage.chunkData(1, -1, byteArrayOf(1, 2, 3))),
        )
        assertEquals(
            "83 ffffffef 00000005 0000012c 00".replace(" ", ""),
            HexFormat.of().formatHex(ServerMessage.blockUpdate(-17, 5, 300, 0)),
        )
    }

    @Test
    fun `규칙에 맞지 않는 메시지는 ProtocolException이다`() {
        assertFailsWith<ProtocolException>("모르는 타입") { decode("7f") }
        assertFailsWith<ProtocolException>("빈 메시지") { decode("") }
        assertFailsWith<ProtocolException>("좌표가 모자람") { decode("02 ffffffff") }
        assertFailsWith<ProtocolException>("남는 바이트") { decode("02 ffffffff 00000002 00") }
        assertFailsWith<ProtocolException>("문자열 길이가 메시지보다 김") { decode("01 0010 61") }
        assertFailsWith<ProtocolException>("UTF-8이 아닌 바이트") { decode("01 0001 ff 0001 77") }
    }
}
