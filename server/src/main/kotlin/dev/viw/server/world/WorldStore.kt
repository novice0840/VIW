package dev.viw.server.world

import dev.viw.server.net.Pose

/** 저장할 청크 하나. bytes는 encodeChunk가 만든 복사본이라, 저장하는 동안 월드가 청크를 또 바꿔도 섞이지 않는다. */
class ChunkSnapshot(val cx: Int, val cz: Int, val bytes: ByteArray)

/** 저장할 플레이어 하나의 마지막 위치와 시선 */
data class PlayerSnapshot(val nickname: String, val pose: Pose)

/**
 * 월드를 저장하고 불러오는 곳
 *
 * WorldActor는 DB를 모르고 이 인터페이스만 안다. 실제 구현은 store 패키지의 JdbcWorldStore(MySQL)이고,
 * WorldActor 테스트에서는 메모리에 두는 가짜로 바꿔 끼운다 — PlayerLink와 같은 방식이다.
 *
 * 모든 함수가 DB를 기다리는(blocking) 호출이다. 월드 코루틴에서 직접 부르면 DB가 느린 동안
 * 월드 전체가 멈추므로, WorldActor는 이 함수들을 IO 디스패처에서 부르고 결과를 명령으로 돌려받는다.
 */
interface WorldStore {
    /** 월드의 시드를 읽는다. 처음 보는 월드면 newSeed로 만들어 저장하고 그 값을 돌려준다. */
    fun loadOrCreateWorld(worldId: String, newSeed: Int): Int

    /** 저장된 청크의 바이트(ChunkCodec 형식). 저장된 적 없는 청크면 null — 시드로 생성하면 된다. */
    fun loadChunk(worldId: String, cx: Int, cz: Int): ByteArray?

    /** 이 닉네임이 마지막으로 있던 곳. 처음 들어오는 닉네임이면 null */
    fun loadPlayer(worldId: String, nickname: String): Pose?

    /**
     * 청크와 플레이어를 한 트랜잭션으로 저장한다. 같은 키가 있으면 덮어쓴다.
     * 중간에 실패하면 아무것도 저장되지 않는다 — 블록은 바뀌었는데 플레이어 위치는 옛날인 식으로 섞이지 않는다.
     */
    fun save(worldId: String, chunks: List<ChunkSnapshot>, players: List<PlayerSnapshot>)
}
