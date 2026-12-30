import { describe, expect, it } from 'vitest';
import { loadServerJoinInfo, saveServerJoinInfo, validateServerJoinInfo } from './serverJoin';

/** 테스트용 localStorage — getItem/setItem만 쓴다 */
function memoryStorage(initial: Record<string, string> = {}): Storage {
  const data = new Map(Object.entries(initial));
  return {
    getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => void data.set(key, value),
  } as Storage;
}

describe('접속 정보 기억', () => {
  it('저장한 값을 그대로 다시 읽는다', () => {
    const storage = memoryStorage();
    saveServerJoinInfo(storage, { server: 'localhost:8080', nickname: 'steve', worldId: 'castle' });
    expect(loadServerJoinInfo(storage)).toEqual({ server: 'localhost:8080', nickname: 'steve', worldId: 'castle' });
  });

  it('저장한 적이 없거나 localStorage를 쓸 수 없으면 기본값이다', () => {
    for (const storage of [memoryStorage(), null]) {
      const info = loadServerJoinInfo(storage);
      expect(info.server).toBe('');
      expect(info.worldId).toBe('world');
      expect(info.nickname).toMatch(/^player\d+$/);
    }
  });

  it('깨진 값은 읽을 수 있는 필드만 쓰고 나머지는 기본값으로 채운다', () => {
    expect(loadServerJoinInfo(memoryStorage({ 'viw.serverJoin': '{not json' })).worldId).toBe('world');
    const partial = loadServerJoinInfo(memoryStorage({ 'viw.serverJoin': '{"nickname":"alex","worldId":3}' }));
    expect(partial).toMatchObject({ server: '', nickname: 'alex', worldId: 'world' });
  });

  it('저장하다 실패해도 예외를 던지지 않는다', () => {
    const full = {
      setItem: () => {
        throw new DOMException('quota', 'QuotaExceededError');
      },
    } as unknown as Storage;
    expect(() => saveServerJoinInfo(full, { server: '', nickname: 'a', worldId: 'b' })).not.toThrow();
  });
});

describe('접속 정보 검사', () => {
  it('앞뒤 공백을 지운다', () => {
    expect(validateServerJoinInfo({ server: ' localhost:8080 ', nickname: ' steve ', worldId: ' castle ' })).toEqual({
      server: 'localhost:8080',
      nickname: 'steve',
      worldId: 'castle',
    });
  });

  it('비었거나 서버 제한보다 길면 고쳐야 할 점을 돌려준다', () => {
    expect(validateServerJoinInfo({ server: '', nickname: '   ', worldId: 'w' })).toContain('닉네임');
    expect(validateServerJoinInfo({ server: '', nickname: 'a'.repeat(17), worldId: 'w' })).toContain('닉네임');
    expect(validateServerJoinInfo({ server: '', nickname: 'a', worldId: '' })).toContain('월드 id');
    expect(validateServerJoinInfo({ server: '', nickname: 'a', worldId: 'w'.repeat(65) })).toContain('월드 id');
  });
});
