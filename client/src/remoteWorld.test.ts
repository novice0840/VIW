import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { serverUrl } from './remoteWorld';

describe('serverUrl', () => {
  beforeEach(() => {
    vi.stubGlobal('location', { protocol: 'https:', host: 'page.example' });
    vi.stubEnv('VITE_GAME_SERVER', '');
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  it('비어 있고 기본 서버도 없으면 페이지와 같은 호스트로 접속한다', () => {
    expect(serverUrl('')).toBe('wss://page.example/ws');
  });

  it('비어 있으면 기본 서버로 접속한다', () => {
    vi.stubEnv('VITE_GAME_SERVER', 'api.example');
    expect(serverUrl('')).toBe('wss://api.example/ws');
  });

  it('기본 서버에 스킴까지 있으면 그대로 쓴다', () => {
    vi.stubEnv('VITE_GAME_SERVER', 'wss://api.example/game');
    expect(serverUrl('')).toBe('wss://api.example/game');
  });

  it('입력한 주소가 기본 서버보다 우선한다', () => {
    vi.stubEnv('VITE_GAME_SERVER', 'api.example');
    expect(serverUrl('other.example:8080')).toBe('wss://other.example:8080/ws');
  });

  it('http 페이지에서는 ws로 접속한다', () => {
    vi.stubGlobal('location', { protocol: 'http:', host: 'localhost:5173' });
    expect(serverUrl('')).toBe('ws://localhost:5173/ws');
  });
});
