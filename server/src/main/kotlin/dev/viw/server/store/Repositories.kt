package dev.viw.server.store

import org.springframework.data.jpa.repository.JpaRepository

// 인터페이스만 선언하면 Spring Data가 실행 시점에 구현을 만들어 빈으로 등록한다.
// findById, findAllById, save, saveAll 같은 기본 메서드는 JpaRepository에 이미 있다.

interface WorldRepository : JpaRepository<WorldEntity, String>

interface ChunkRepository : JpaRepository<ChunkEntity, ChunkKey>

interface PlayerRepository : JpaRepository<PlayerEntity, PlayerKey>
