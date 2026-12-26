-- 서버 월드 저장 구조. 클라이언트 IndexedDB(worldStore.ts)의 worlds / chunks store를 RDB로 옮긴 것이다.
--
-- Flyway가 서버 시작 때 이 파일을 한 번 실행하고, flyway_schema_history 테이블에 V1을 적용했다고 기록한다.
-- 한 번 적용한 파일은 고치지 않는다 (체크섬이 달라져 서버가 뜨지 않는다). 바꿀 게 생기면 V2__...sql을 새로 만든다.
--
-- id와 닉네임은 utf8mb4_bin으로 비교한다. MySQL 기본 정렬 규칙(utf8mb4_0900_ai_ci)은 대소문자와 악센트를
-- 무시해서 'Steve'와 'steve'를 같은 키로 본다. 서버 메모리의 맵은 정확히 같은 문자열만 같다고 보므로 맞춘다.

CREATE TABLE worlds (
    id         VARCHAR(64)  NOT NULL,
    seed       INT          NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id)
) DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

-- 바뀐 청크만 저장한다. 없는 청크는 시드로 다시 생성하면 같은 지형이 나온다.
-- bytes는 ChunkCodec의 형식 그대로다 ([포맷 버전 1바이트][블록 16384바이트]). BLOB은 최대 64KB라 들어간다.
--
-- 기본 키 (world_id, cx, cz)는 IndexedDB의 배열 키 [worldId, cx, cz]와 같은 역할이다.
-- 복합 키도 앞 열부터 차례로 정렬되므로, world_id = ? 조건만으로 한 월드의 청크를 인덱스로 찾을 수 있다.
CREATE TABLE chunks (
    world_id   VARCHAR(64)  NOT NULL,
    cx         INT          NOT NULL,
    cz         INT          NOT NULL,
    bytes      BLOB         NOT NULL,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (world_id, cx, cz),
    CONSTRAINT fk_chunks_world FOREIGN KEY (world_id) REFERENCES worlds (id) ON DELETE CASCADE
) DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

-- 계정이 없어 닉네임으로 플레이어를 구분한다. 같은 닉네임으로 다시 들어오면 이 자리에서 이어서 한다.
-- 위치는 큰 좌표에서도 정밀해야 해서 DOUBLE, 각도는 프로토콜과 같이 FLOAT다.
CREATE TABLE players (
    world_id   VARCHAR(64)  NOT NULL,
    nickname   VARCHAR(16)  NOT NULL,
    x          DOUBLE       NOT NULL,
    y          DOUBLE       NOT NULL,
    z          DOUBLE       NOT NULL,
    yaw        FLOAT        NOT NULL,
    pitch      FLOAT        NOT NULL,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (world_id, nickname),
    CONSTRAINT fk_players_world FOREIGN KEY (world_id) REFERENCES worlds (id) ON DELETE CASCADE
) DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;
