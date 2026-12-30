package dev.viw.server.store

import dev.viw.server.TestcontainersConfiguration
import dev.viw.server.net.Pose
import dev.viw.server.world.ChunkSnapshot
import dev.viw.server.world.PlayerSnapshot
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * 실제 MySQL(Testcontainers)에 대고 JPA 매핑과 트랜잭션을 확인하는 테스트
 *
 * 스프링 컨텍스트가 뜰 때 Flyway가 V1 마이그레이션을 적용하고, Hibernate가 엔티티와 테이블이 맞는지 검사한다(validate).
 * 그래서 컨텍스트가 뜨는 것만으로 스키마 SQL과 엔티티 매핑이 MySQL에서 맞는지 확인된다.
 * 컨텍스트(와 DB)를 테스트끼리 공유하므로 테스트마다 다른 월드 id를 쓴다.
 * NONE: 웹 서버를 띄우지 않는다. 저장소만 보면 된다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration::class)
class JpaWorldStoreTest(@Autowired private val store: JpaWorldStore) {

    @Test
    fun `처음 보는 월드는 받은 시드로 만들고, 그다음부터는 저장된 시드를 돌려준다`() {
        assertEquals(1234, store.loadOrCreateWorld("seed-world", 1234))
        assertEquals(1234, store.loadOrCreateWorld("seed-world", 9999))
    }

    @Test
    fun `청크는 저장한 바이트 그대로 돌아오고, 다시 저장하면 덮어쓴다`() {
        store.loadOrCreateWorld("chunk-world", 1)
        assertNull(store.loadChunk("chunk-world", -3, 5))

        val first = ByteArray(16385) { (it % 7).toByte() }
        store.save("chunk-world", listOf(ChunkSnapshot(-3, 5, first)), emptyList())
        assertContentEquals(first, store.loadChunk("chunk-world", -3, 5))

        val second = ByteArray(16385) { 3 }
        store.save("chunk-world", listOf(ChunkSnapshot(-3, 5, second)), emptyList())
        assertContentEquals(second, store.loadChunk("chunk-world", -3, 5))
        // 다른 좌표는 건드리지 않는다
        assertNull(store.loadChunk("chunk-world", -3, 6))
    }

    @Test
    fun `플레이어 위치를 닉네임으로 저장하고 다시 읽는다`() {
        store.loadOrCreateWorld("player-world", 1)
        store.save("player-world", emptyList(), listOf(PlayerSnapshot("steve", Pose(1.5, 30.0, -2.25, 0.5f, -0.25f))))
        store.save("player-world", emptyList(), listOf(PlayerSnapshot("steve", Pose(100.0, 31.0, 7.0, 1f, 0f))))

        assertEquals(Pose(100.0, 31.0, 7.0, 1f, 0f), store.loadPlayer("player-world", "steve"))
        assertNull(store.loadPlayer("player-world", "alex"))
    }

    @Test
    fun `닉네임은 대소문자를 구분한다`() {
        // 기본 정렬 규칙(utf8mb4_0900_ai_ci)이었다면 두 행이 같은 키로 부딪혀 하나만 남는다.
        store.loadOrCreateWorld("case-world", 1)
        store.save(
            "case-world",
            emptyList(),
            listOf(PlayerSnapshot("Steve", Pose(1.0, 1.0, 1.0, 0f, 0f)), PlayerSnapshot("steve", Pose(2.0, 2.0, 2.0, 0f, 0f))),
        )

        assertEquals(1.0, store.loadPlayer("case-world", "Steve")?.x)
        assertEquals(2.0, store.loadPlayer("case-world", "steve")?.x)
    }

    @Test
    fun `저장하다 하나라도 실패하면 아무것도 저장되지 않는다`() {
        store.loadOrCreateWorld("tx-world", 1)
        // 청크는 먼저 들어가지만, 닉네임이 VARCHAR(16)보다 길어 플레이어에서 실패한다 → 청크도 롤백
        assertFailsWith<DataAccessException> {
            store.save(
                "tx-world",
                listOf(ChunkSnapshot(0, 0, ByteArray(16385))),
                listOf(PlayerSnapshot("a".repeat(17), Pose(0.0, 0.0, 0.0, 0f, 0f))),
            )
        }

        assertNull(store.loadChunk("tx-world", 0, 0))
    }
}
