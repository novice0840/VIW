package dev.viw.server.world

import dev.viw.server.net.Pose
import java.util.concurrent.ConcurrentHashMap

/**
 * WorldActor 테스트용 저장소. DB 대신 맵에 둔다
 *
 * 실제 스레드에서 도는 테스트도 있어 ConcurrentHashMap을 쓴다.
 * JPA 매핑과 트랜잭션은 JpaWorldStoreTest가 실제 MySQL로 따로 검증한다.
 */
class InMemoryWorldStore : WorldStore {
    val seeds = ConcurrentHashMap<String, Int>()
    val chunks = ConcurrentHashMap<Triple<String, Int, Int>, ByteArray>()
    val players = ConcurrentHashMap<Pair<String, String>, Pose>()

    /** true면 다음 save 한 번이 실패한다 */
    @Volatile
    var failNextSave = false

    @Volatile
    var saveCount = 0
        private set

    override fun loadOrCreateWorld(worldId: String, newSeed: Int): Int = seeds.getOrPut(worldId) { newSeed }

    override fun loadChunk(worldId: String, cx: Int, cz: Int): ByteArray? = chunks[Triple(worldId, cx, cz)]

    override fun loadPlayer(worldId: String, nickname: String): Pose? = players[worldId to nickname]

    override fun save(worldId: String, chunks: List<ChunkSnapshot>, players: List<PlayerSnapshot>) {
        if (failNextSave) {
            failNextSave = false
            throw IllegalStateException("저장 실패 (테스트)")
        }
        for (c in chunks) this.chunks[Triple(worldId, c.cx, c.cz)] = c.bytes
        for (p in players) this.players[worldId to p.nickname] = p.pose
        saveCount++
    }

    fun chunk(worldId: String, cx: Int, cz: Int): Chunk? = loadChunk(worldId, cx, cz)?.let { decodeChunk(cx, cz, it) }
}
