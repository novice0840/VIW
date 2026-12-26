package dev.viw.server.store

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.io.Serializable

// 테이블 구조는 db/migration/V1__create_world_tables.sql이 정한다. 여기 엔티티는 그 테이블에 맞춘 것이고,
// 서버가 뜰 때 Hibernate가 둘이 맞는지 검사한다 (ddl-auto=validate).
//
// 열 이름은 따로 적지 않아도 스프링 부트의 이름 규칙이 worldId → world_id처럼 바꿔 준다.
// updated_at, created_at은 DB가 기본값으로 채우므로 엔티티에 넣지 않는다 — 매핑하지 않은 열은 JPA가 건드리지 않는다.
//
// 어노테이션에 붙은 `@field:`는 Kotlin 생성자 프로퍼티의 어노테이션을 자바 필드에 붙이라는 뜻이다.
// 생략하면 생성자 매개변수에 붙을 수 있고, 그러면 JPA가 보지 못한다.

/**
 * 월드 하나. 시드만 있으면 지형을 다시 만들 수 있다.
 */
@Entity
@Table(name = "worlds")
class WorldEntity(
    // 테이블의 열 이름은 id다. 이름 규칙대로면 worldId → world_id가 되어 validate에서 걸리므로 직접 적는다.
    @field:Id
    @field:Column(name = "id")
    private val worldId: String,
    val seed: Int,
) : AssignedIdEntity<String>() {
    // Persistable.getId()를 구현한다. 프로퍼티 이름을 id로 하면 Kotlin이 만드는 getId()와 겹쳐서 이름을 달리했다.
    override fun getId(): String = worldId
}

/**
 * chunks 테이블의 복합 기본 키 (world_id, cx, cz)
 *
 * 복합 키 클래스는 equals/hashCode가 값으로 비교해야 한다. 영속성 컨텍스트가 엔티티를 키로 찾기 때문이다.
 * data class가 그걸 만들어 준다. Serializable은 JPA 명세가 키 클래스에 요구한다.
 */
@Embeddable
data class ChunkKey(val worldId: String, val cx: Int, val cz: Int) : Serializable

/**
 * 바뀐 청크 하나. bytes는 ChunkCodec 형식([포맷 버전][블록 16384개])이다.
 *
 * bytes가 var인 이유: DB에서 읽은 엔티티의 bytes를 바꾸면, 트랜잭션이 끝날 때 Hibernate가 읽었을 때의 값과
 * 비교해(변경 감지, dirty checking) 달라진 엔티티만 UPDATE한다. save()를 다시 부를 필요가 없다.
 */
@Entity
@Table(name = "chunks")
class ChunkEntity(
    @field:EmbeddedId
    private val key: ChunkKey,
    // 테이블의 BLOB(최대 64KB)과 맞춘다. 적지 않으면 Hibernate는 byte[]를 VARBINARY(255)로 여겨 검사에서 실패한다.
    @field:Column(columnDefinition = "blob")
    var bytes: ByteArray,
) : AssignedIdEntity<ChunkKey>() {
    override fun getId(): ChunkKey = key
}

/** players 테이블의 복합 기본 키 (world_id, nickname) */
@Embeddable
data class PlayerKey(val worldId: String, val nickname: String) : Serializable

/**
 * 닉네임 하나의 마지막 위치와 시선
 */
@Entity
@Table(name = "players")
class PlayerEntity(
    @field:EmbeddedId
    private val key: PlayerKey,
    var x: Double,
    var y: Double,
    var z: Double,
    var yaw: Float,
    var pitch: Float,
) : AssignedIdEntity<PlayerKey>() {
    override fun getId(): PlayerKey = key
}
