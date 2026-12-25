package dev.viw.server.store

import dev.viw.server.net.Pose
import dev.viw.server.world.ChunkSnapshot
import dev.viw.server.world.PlayerSnapshot
import dev.viw.server.world.WorldStore
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.support.TransactionTemplate

// 있으면 덮어쓰고 없으면 넣는다(upsert). 기본 키가 겹치면 INSERT 대신 UPDATE 부분이 실행된다.
// `AS new`는 넣으려던 행에 붙인 이름이다. 예전 문법 VALUES(bytes)는 MySQL 8.0.20부터 쓰지 말라고 한다.
private const val UPSERT_CHUNK = """
    INSERT INTO chunks (world_id, cx, cz, bytes) VALUES (?, ?, ?, ?) AS new
    ON DUPLICATE KEY UPDATE bytes = new.bytes
"""

private const val UPSERT_PLAYER = """
    INSERT INTO players (world_id, nickname, x, y, z, yaw, pitch) VALUES (?, ?, ?, ?, ?, ?, ?) AS new
    ON DUPLICATE KEY UPDATE x = new.x, y = new.y, z = new.z, yaw = new.yaw, pitch = new.pitch
"""

/**
 * MySQL에 월드를 저장하는 WorldStore 구현
 *
 * JdbcTemplate과 TransactionTemplate은 스프링 부트가 DataSource를 보고 자동으로 만들어 주입한다.
 * 이 클래스의 함수는 여러 스레드(월드마다의 IO 코루틴, 접속 스레드)에서 동시에 불린다. JdbcTemplate은
 * 호출마다 커넥션 풀에서 커넥션을 빌려 쓰고 돌려주므로, 필드에 상태를 두지 않는 한 동시에 불러도 안전하다.
 */
@Repository
class JdbcWorldStore(
    private val jdbc: JdbcTemplate,
    private val tx: TransactionTemplate,
) : WorldStore {

    override fun loadOrCreateWorld(worldId: String, newSeed: Int): Int {
        val saved = jdbc.query("SELECT seed FROM worlds WHERE id = ?", { rs, _ -> rs.getInt("seed") }, worldId)
        if (saved.isNotEmpty()) return saved.single()
        // 같은 월드를 동시에 만들려는 경우는 없다 — WorldRegistry가 월드 id마다 한 번만 부른다.
        jdbc.update("INSERT INTO worlds (id, seed) VALUES (?, ?)", worldId, newSeed)
        return newSeed
    }

    override fun loadChunk(worldId: String, cx: Int, cz: Int): ByteArray? =
        jdbc.query(
            "SELECT bytes FROM chunks WHERE world_id = ? AND cx = ? AND cz = ?",
            { rs, _ -> rs.getBytes("bytes") },
            worldId, cx, cz,
        ).singleOrNull()

    override fun loadPlayer(worldId: String, nickname: String): Pose? =
        jdbc.query(
            "SELECT x, y, z, yaw, pitch FROM players WHERE world_id = ? AND nickname = ?",
            { rs, _ ->
                Pose(rs.getDouble("x"), rs.getDouble("y"), rs.getDouble("z"), rs.getFloat("yaw"), rs.getFloat("pitch"))
            },
            worldId, nickname,
        ).singleOrNull()

    override fun save(worldId: String, chunks: List<ChunkSnapshot>, players: List<PlayerSnapshot>) {
        if (chunks.isEmpty() && players.isEmpty()) return
        // 람다 안의 쿼리가 모두 같은 커넥션, 같은 트랜잭션에서 실행된다. 람다가 예외를 던지면 전부 롤백된다.
        tx.executeWithoutResult {
            // batchUpdate는 같은 SQL에 인자만 바꿔 여러 번 실행하는 걸 한 번에 보낸다. 청크마다 왕복하지 않는다.
            if (chunks.isNotEmpty()) {
                jdbc.batchUpdate(UPSERT_CHUNK, chunks.map { arrayOf<Any>(worldId, it.cx, it.cz, it.bytes) })
            }
            if (players.isNotEmpty()) {
                jdbc.batchUpdate(
                    UPSERT_PLAYER,
                    players.map { (nickname, p) -> arrayOf<Any>(worldId, nickname, p.x, p.y, p.z, p.yaw, p.pitch) },
                )
            }
        }
    }
}
