package dev.viw.server.world

import java.security.MessageDigest
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Kotlin 지형 생성이 클라이언트(TS)와 블록 하나까지 같은지 확인한다
 *
 * terrain-golden.txt는 client/src/terrainGolden.test.ts가 TS로 생성한 청크의 해시다.
 * 이 테스트가 실패하면 Kotlin 포팅이 TS와 어긋났다는 뜻이다. 그대로 두면 서버가 보낸 청크와
 * 클라이언트가 직접 만든 청크가 달라 경계에서 지형이 끊긴다.
 *
 * Spring 기능을 쓰지 않는 순수 계산이라 @SpringBootTest 없이 돌린다 — 앱 전체를 띄우지 않아 빠르다.
 */
class TerrainGoldenTest {

    private data class Case(val seed: Int, val cx: Int, val cz: Int, val sha256: String)

    private fun loadCases(): List<Case> {
        // src/test/resources 아래 파일은 테스트 classpath의 루트에 놓인다. 앞의 /는 "루트에서부터"라는 뜻이다.
        val text = checkNotNull(javaClass.getResource("/terrain-golden.txt")) { "terrain-golden.txt가 없다" }.readText()
        return text.lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line ->
                val (seed, cx, cz, hash) = line.trim().split(" ")
                Case(seed.toInt(), cx.toInt(), cz.toInt(), hash)
            }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test
    fun `fixture의 모든 청크가 TS와 같은 블록으로 생성된다`() {
        val cases = loadCases()
        // 파싱이 잘못돼 케이스가 0개면 아래 비교가 아무것도 검사하지 않고 통과해 버린다.
        assertTrue(cases.isNotEmpty(), "fixture에 청크가 하나도 없다")

        // 하나가 틀려도 멈추지 않고 전부 모은다 — 어느 시드·좌표가 틀렸는지 한 번에 보여야 원인을 좁히기 쉽다.
        val mismatches = cases.filter { (seed, cx, cz, expected) ->
            sha256Hex(Chunk.generate(cx, cz, Noise(seed)).blocks) != expected
        }
        assertEquals(
            emptyList(),
            mismatches.map { "seed=${it.seed} chunk=(${it.cx}, ${it.cz})" },
            "TS와 다르게 생성된 청크 ${mismatches.size}/${cases.size}개",
        )
    }
}
