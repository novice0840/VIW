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
    fun `서버 메시지 바이트`() {
        // 32.5 = 0x4040400000000000, 21.0 = 0x4035000000000000 (IEEE 754 double)
        assertEquals(
            "81 00000007 fffffffe 4040400000000000 4035000000000000 4040400000000000".replace(" ", ""),
            HexFormat.of().formatHex(ServerMessage.welcome(7, -2, 32.5, 21.0, 32.5)),
        )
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
