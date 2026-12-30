import { describe, expect, it } from 'vitest';
import { BlockType } from './block';
import {
  ServerMessageType,
  decodeServerMessage,
  encodeChunkRequest,
  encodeJoin,
  encodeMove,
  encodeSetBlock,
  type Pose,
} from './protocol';

// 아래 16진수 문자열은 server/.../net/ProtocolTest.kt에도 똑같이 있다. 한쪽에서 바이트 배치를 바꾸면
// 그쪽 테스트가 깨지고, 양쪽을 함께 고쳐야 통과한다 — 두 언어가 같은 명세를 보게 하는 장치다.

// 1.5 = 0x3ff8…, 20.0 = 0x4034…, -2.5 = 0xc004… (f64) / 0.5 = 0x3f000000, -0.25 = 0xbe800000 (f32)
const POSE: Pose = { position: [1.5, 20, -2.5], yaw: 0.5, pitch: -0.25 };
const POSE_HEX = '3ff8000000000000 4034000000000000 c004000000000000 3f000000 be800000';
const INFO = { id: 3, nickname: '가', pose: POSE };
const INFO_HEX = `00000003 0003 eab080 ${POSE_HEX}`;

function hex(bytes: Uint8Array): string {
  return [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('');
}

function fromHex(text: string): ArrayBuffer {
  const clean = text.replace(/ /g, '');
  const bytes = new Uint8Array(clean.length / 2);
  for (let i = 0; i < bytes.length; i++) bytes[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16);
  return bytes.buffer;
}

describe('클라이언트 메시지 인코딩', () => {
  it('Join의 문자열 길이는 글자 수가 아니라 UTF-8 바이트 수다', () => {
    // "가".length는 1이지만 UTF-8로는 EA B0 80 세 바이트다.
    expect(hex(encodeJoin('가', 'w'))).toBe('010003eab080000177');
  });

  it('청크 요청과 블록 변경의 좌표는 빅엔디언 i32다', () => {
    expect(hex(encodeChunkRequest(-1, 2))).toBe('02ffffffff00000002');
    expect(hex(encodeSetBlock(-17, 5, 300, BlockType.Stone))).toBe('03ffffffef000000050000012c03');
  });

  it('Move는 발 위치 f64 세 개와 각도 f32 두 개다', () => {
    expect(hex(encodeMove(POSE))).toBe(`04${POSE_HEX}`.replace(/ /g, ''));
  });
});

describe('서버 메시지 디코딩', () => {
  it('Welcome', () => {
    // 32.5 = 0x4040400000000000, 21.0 = 0x4035000000000000 (IEEE 754 double)
    // 1.5 = 0x3fc00000, -0.5 = 0xbf000000 (IEEE 754 float). 끝의 u16은 다른 플레이어 수다.
    const head = '81 00000007 fffffffe 4040400000000000 4035000000000000 4040400000000000 3fc00000 bf000000';
    expect(decodeServerMessage(fromHex(`${head} 0000`))).toEqual({
      type: ServerMessageType.Welcome,
      playerId: 7,
      seed: -2,
      pose: { position: [32.5, 21, 32.5], yaw: 1.5, pitch: -0.5 },
      others: [],
    });
    expect(decodeServerMessage(fromHex(`${head} 0001 ${INFO_HEX}`))).toMatchObject({ others: [INFO] });
  });

  it('PlayerJoin, PlayerLeave, PlayerState', () => {
    expect(decodeServerMessage(fromHex(`84 ${INFO_HEX}`))).toEqual({ type: ServerMessageType.PlayerJoin, player: INFO });
    expect(decodeServerMessage(fromHex('85 00000003'))).toEqual({ type: ServerMessageType.PlayerLeave, id: 3 });
    expect(decodeServerMessage(fromHex(`86 00000003 ${POSE_HEX}`))).toEqual({
      type: ServerMessageType.PlayerState,
      id: 3,
      pose: POSE,
    });
  });

  it('ChunkData는 나머지 바이트 전부가 청크다', () => {
    const message = decodeServerMessage(fromHex('82 00000001 ffffffff 010203'));
    expect(message).toMatchObject({ type: ServerMessageType.ChunkData, cx: 1, cz: -1 });
    expect(message.type === ServerMessageType.ChunkData && [...message.bytes]).toEqual([1, 2, 3]);
  });

  it('BlockUpdate', () => {
    expect(decodeServerMessage(fromHex('83 ffffffef 00000005 0000012c 00'))).toEqual({
      type: ServerMessageType.BlockUpdate,
      x: -17,
      y: 5,
      z: 300,
      block: BlockType.Air,
    });
  });

  it('모르는 타입이나 길이가 맞지 않는 메시지는 예외다', () => {
    expect(() => decodeServerMessage(fromHex(''))).toThrow();
    expect(() => decodeServerMessage(fromHex('7f'))).toThrow();
    expect(() => decodeServerMessage(fromHex('83 ffffffef 00000005'))).toThrow();
    expect(() => decodeServerMessage(fromHex('83 ffffffef 00000005 0000012c 00 00'))).toThrow();
    // 닉네임 길이(0x0010 = 16바이트)가 남은 메시지보다 길다
    expect(() => decodeServerMessage(fromHex('84 00000003 0010 eab080'))).toThrow();
    // 닉네임이 올바른 UTF-8이 아니다
    expect(() => decodeServerMessage(fromHex(`84 00000003 0001 ff ${POSE_HEX}`))).toThrow();
  });
});
