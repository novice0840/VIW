package dev.viw.server.store

import dev.viw.server.net.Pose
import dev.viw.server.world.ChunkSnapshot
import dev.viw.server.world.PlayerSnapshot
import dev.viw.server.world.WorldStore
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import kotlin.jvm.optionals.getOrNull

/**
 * JPA로 월드를 저장하는 WorldStore 구현
 *
 * 이 클래스의 함수는 여러 스레드(월드마다의 IO 코루틴, 접속 스레드)에서 동시에 불린다.
 * @Transactional 함수는 호출마다 자기 트랜잭션과 영속성 컨텍스트(EntityManager)를 따로 가지므로 서로 섞이지 않는다.
 *
 * @Transactional은 스프링이 이 클래스를 감싼 프록시에서 동작한다. 그래서 같은 클래스 안에서 자기 함수를
 * this로 부르면 트랜잭션이 걸리지 않는다 — 여기서는 그런 호출이 없다.
 */
@Repository
class JpaWorldStore(
    private val worlds: WorldRepository,
    private val chunks: ChunkRepository,
    private val players: PlayerRepository,
) : WorldStore {

    @Transactional
    override fun loadOrCreateWorld(worldId: String, newSeed: Int): Int {
        worlds.findById(worldId).getOrNull()?.let { return it.seed }
        // 같은 월드를 동시에 만들려는 경우는 없다 — WorldRegistry가 월드 id마다 한 번만 부른다.
        return worlds.save(WorldEntity(worldId, newSeed)).seed
    }

    // readOnly: 바꿀 게 없다고 알려 준다. Hibernate는 끝날 때 변경 감지를 건너뛰고, 읽은 엔티티의 스냅숏도 덜 남긴다.
    @Transactional(readOnly = true)
    override fun loadChunk(worldId: String, cx: Int, cz: Int): ByteArray? =
        chunks.findById(ChunkKey(worldId, cx, cz)).getOrNull()?.bytes

    @Transactional(readOnly = true)
    override fun loadPlayer(worldId: String, nickname: String): Pose? =
        players.findById(PlayerKey(worldId, nickname)).getOrNull()?.let { Pose(it.x, it.y, it.z, it.yaw, it.pitch) }

    /**
     * 있는 행은 고치고 없는 행은 넣는다 (upsert)
     *
     * 1. 저장할 키들을 한 번에 조회한다 (findAllById → SELECT ... WHERE 키 IN (...)).
     * 2. 있던 엔티티는 필드만 바꾼다. 트랜잭션이 끝날 때 변경 감지가 UPDATE를 만든다.
     * 3. 없던 키는 새 엔티티로 saveAll한다. isNew가 true라 merge 없이 바로 INSERT된다 (AssignedIdEntity 참고).
     *
     * 함수 전체가 한 트랜잭션이라, 중간에 실패하면 청크와 플레이어 모두 저장되지 않는다.
     */
    @Transactional
    override fun save(worldId: String, chunks: List<ChunkSnapshot>, players: List<PlayerSnapshot>) {
        saveChunks(worldId, chunks)
        savePlayers(worldId, players)
        // 원래는 트랜잭션을 커밋할 때 SQL이 나간다. 여기서 미리 내보내면, DB 오류(열 길이 초과 등)가
        // 이 함수 안에서 나서 @Repository의 예외 변환을 거쳐 DataAccessException으로 나간다.
        this.chunks.flush()
    }

    private fun saveChunks(worldId: String, snapshots: List<ChunkSnapshot>) {
        if (snapshots.isEmpty()) return
        val existing = chunks.findAllById(snapshots.map { ChunkKey(worldId, it.cx, it.cz) }).associateBy { it.id }
        val created = snapshots.mapNotNull { snapshot ->
            val key = ChunkKey(worldId, snapshot.cx, snapshot.cz)
            val entity = existing[key]
            if (entity != null) {
                entity.bytes = snapshot.bytes
                null
            } else {
                ChunkEntity(key, snapshot.bytes)
            }
        }
        chunks.saveAll(created)
    }

    private fun savePlayers(worldId: String, snapshots: List<PlayerSnapshot>) {
        if (snapshots.isEmpty()) return
        val existing = players.findAllById(snapshots.map { PlayerKey(worldId, it.nickname) }).associateBy { it.id }
        val created = snapshots.mapNotNull { (nickname, pose) ->
            val key = PlayerKey(worldId, nickname)
            val entity = existing[key]
            if (entity != null) {
                entity.x = pose.x
                entity.y = pose.y
                entity.z = pose.z
                entity.yaw = pose.yaw
                entity.pitch = pose.pitch
                null
            } else {
                PlayerEntity(key, pose.x, pose.y, pose.z, pose.yaw, pose.pitch)
            }
        }
        players.saveAll(created)
    }
}
