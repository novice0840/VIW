package dev.viw.server.store

import jakarta.persistence.MappedSuperclass
import jakarta.persistence.PostLoad
import jakarta.persistence.PostPersist
import jakarta.persistence.Transient
import org.springframework.data.domain.Persistable

/**
 * 키를 DB가 아니라 우리가 정하는 엔티티의 공통 부모 (월드 id, 청크 좌표, 닉네임)
 *
 * Spring Data의 save()는 엔티티가 새것인지(isNew)를 보고 persist(INSERT)와 merge 중 하나를 고른다.
 * 기본 규칙은 "id가 null이면 새것"이라, 키를 직접 넣은 엔티티는 항상 새것이 아니라고 보고 merge한다.
 * merge는 같은 키의 행이 있는지 먼저 SELECT하므로, 새 청크를 넣을 때마다 쓸모없는 조회가 한 번씩 붙는다.
 *
 * Persistable을 구현하면 isNew를 직접 정할 수 있다. 생성자로 만든 엔티티는 새것이고,
 * DB에서 읽었거나(@PostLoad) 한 번 저장한(@PostPersist) 엔티티는 새것이 아니다.
 */
@MappedSuperclass
abstract class AssignedIdEntity<ID : Any> : Persistable<ID> {
    // @Transient: 테이블 열이 아니다. JPA가 저장하지도 읽지도 않는다.
    @Transient
    private var persisted = false

    override fun isNew(): Boolean = !persisted

    @PostLoad
    @PostPersist
    protected fun markPersisted() {
        persisted = true
    }
}
