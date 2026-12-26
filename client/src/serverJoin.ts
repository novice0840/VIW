import { MAX_NICKNAME_LENGTH, randomNickname } from './remoteWorld';

// 서버의 MAX_WORLD_ID_LENGTH와 같다. 넘으면 서버가 연결을 끊는다.
export const MAX_WORLD_ID_LENGTH = 64;

const STORAGE_KEY = 'viw.serverJoin';

/**
 * @description 서버 월드에 접속할 때 입력하는 값
 */
export interface ServerJoinInfo {
  /** 서버 주소. 비어 있으면 이 페이지와 같은 호스트 (serverUrl 참고) */
  server: string;
  nickname: string;
  worldId: string;
}

/**
 * @description 지난번 접속에 쓴 값을 읽는 함수. 없으면 기본값이다
 * @param storage localStorage. 쓸 수 없는 브라우저면 null — 기본값을 돌려준다
 *
 * 저장된 값이 깨졌거나 옛 형식이어도 시작 화면이 열려야 하므로, 읽지 못한 필드는 기본값으로 채운다.
 */
export function loadServerJoinInfo(storage: Storage | null): ServerJoinInfo {
  const defaults: ServerJoinInfo = { server: '', nickname: randomNickname(), worldId: 'world' };
  let saved: unknown = null;
  try {
    saved = JSON.parse(storage?.getItem(STORAGE_KEY) ?? 'null');
  } catch {
    // 깨진 JSON. 기본값으로 시작한다.
  }
  if (typeof saved !== 'object' || saved === null) return defaults;

  const record = saved as Record<string, unknown>;
  const text = (value: unknown) => (typeof value === 'string' ? value : null);
  return {
    // 서버 주소는 빈 값도 의미가 있다(같은 호스트). 그래서 ??로 null일 때만 기본값을 쓴다.
    server: text(record.server) ?? defaults.server,
    // 닉네임과 월드 id는 빈 값이면 쓸 수 없어 ||로 빈 문자열도 기본값으로 바꾼다.
    nickname: text(record.nickname) || defaults.nickname,
    worldId: text(record.worldId) || defaults.worldId,
  };
}

/**
 * @description 이번에 접속한 값을 다음에 다시 채울 수 있게 저장하는 함수
 *
 * 저장하지 못해도(사생활 보호 모드, 저장 공간 부족) 접속은 해야 하므로 실패는 무시한다.
 */
export function saveServerJoinInfo(storage: Storage | null, info: ServerJoinInfo) {
  try {
    storage?.setItem(STORAGE_KEY, JSON.stringify(info));
  } catch {
    // 다음에 기본값이 채워질 뿐이다.
  }
}

/**
 * @description 입력값을 서버가 받아 주는 형태로 다듬는 함수
 * @returns 다듬은 값, 또는 고쳐야 할 점(문자열)
 *
 * 서버도 같은 검사를 한다. 여기서 먼저 걸러 접속했다가 끊기는 대신 바로 알려 준다.
 * 길이는 서버(Kotlin String.length)와 같이 UTF-16 코드 단위로 센다 — JS의 length도 같은 단위다.
 */
export function validateServerJoinInfo(info: ServerJoinInfo): ServerJoinInfo | string {
  const nickname = info.nickname.trim();
  const worldId = info.worldId.trim();
  if (nickname.length === 0 || nickname.length > MAX_NICKNAME_LENGTH) {
    return `닉네임은 1–${MAX_NICKNAME_LENGTH}자로 적어 주세요.`;
  }
  if (worldId.length === 0 || worldId.length > MAX_WORLD_ID_LENGTH) {
    return `월드 id는 1–${MAX_WORLD_ID_LENGTH}자로 적어 주세요.`;
  }
  return { server: info.server.trim(), nickname, worldId };
}

/**
 * @description 서버 월드를 여는 주소. main이 이 주소를 읽어 접속한다
 *
 * 로컬 월드처럼 화면 전환을 주소로 한다. 새로 고침하면 같은 서버 월드에 다시 접속한다.
 */
export function serverWorldUrl(info: ServerJoinInfo): string {
  const params = new URLSearchParams({ server: info.server, world: info.worldId, name: info.nickname });
  return `${location.pathname}?${params}`;
}
