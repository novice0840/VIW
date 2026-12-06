import type { BlockType } from './block';
import type { Vec3 } from './math';

// 서버와 주고받는 바이너리 메시지. server/.../net/Protocol.kt와 바이트 하나까지 같아야 한다.
//
// 메시지 하나 = WebSocket 바이너리 프레임 하나 = [타입 1바이트][내용]
// WebSocket이 메시지 경계를 지켜 주므로 길이 헤더 없이 프레임 끝이 곧 메시지 끝이다.
//
// 숫자는 빅엔디언이다. DataView의 get/set은 littleEndian 인자를 생략하면 빅엔디언이고,
// Java ByteBuffer도 기본이 빅엔디언이라 양쪽 다 따로 설정할 필요가 없다.
// (반대로 Float32Array 같은 TypedArray는 CPU의 바이트 순서 — 대개 리틀엔디언 — 를 따른다.)
// - i32: 4바이트 부호 있는 정수 / f64: 8바이트 IEEE 754 / u8: 1바이트
// - 문자열: [UTF-8 바이트 길이 u16][UTF-8 바이트]. 길이는 string.length가 아니라 바이트 수다.

export const enum MessageType {
  // 클라이언트 → 서버
  Join = 0x01,
  ChunkRequest = 0x02,
  SetBlock = 0x03,
  // 서버 → 클라이언트
  Welcome = 0x81,
  ChunkData = 0x82,
  BlockUpdate = 0x83,
}

export interface Welcome {
  type: MessageType.Welcome;
  playerId: number;
  seed: number;
  /** 서버가 정한 스폰 위치 (발 위치) */
  spawn: Vec3;
}

export interface ChunkData {
  type: MessageType.ChunkData;
  cx: number;
  cz: number;
  /** chunkCodec 형식의 청크 바이트 — decodeChunk로 읽는다 */
  bytes: Uint8Array;
}

export interface BlockUpdate {
  type: MessageType.BlockUpdate;
  x: number;
  y: number;
  z: number;
  block: BlockType;
}

export type ServerMessage = Welcome | ChunkData | BlockUpdate;

const encoder = new TextEncoder();

export function encodeJoin(nickname: string, worldId: string): Uint8Array {
  const name = encodeString(nickname);
  const world = encodeString(worldId);
  const bytes = new Uint8Array(1 + name.length + world.length);
  bytes[0] = MessageType.Join;
  bytes.set(name, 1);
  bytes.set(world, 1 + name.length);
  return bytes;
}

export function encodeChunkRequest(cx: number, cz: number): Uint8Array {
  const view = new DataView(new ArrayBuffer(1 + 4 + 4));
  view.setUint8(0, MessageType.ChunkRequest);
  view.setInt32(1, cx);
  view.setInt32(5, cz);
  return new Uint8Array(view.buffer);
}

export function encodeSetBlock(x: number, y: number, z: number, block: BlockType): Uint8Array {
  const view = new DataView(new ArrayBuffer(1 + 4 * 3 + 1));
  view.setUint8(0, MessageType.SetBlock);
  view.setInt32(1, x);
  view.setInt32(5, y);
  view.setInt32(9, z);
  view.setUint8(13, block);
  return new Uint8Array(view.buffer);
}

/**
 * @description 서버가 보낸 바이트를 메시지로 읽는 함수
 * @throws 모르는 타입이거나 길이가 맞지 않으면 — 서버와 클라이언트의 형식이 다르다는 뜻이다
 */
export function decodeServerMessage(buffer: ArrayBuffer): ServerMessage {
  const view = new DataView(buffer);
  if (view.byteLength === 0) throw new Error('빈 메시지');
  const type = view.getUint8(0);

  switch (type) {
    case MessageType.Welcome:
      expectLength(view, 1 + 4 + 4 + 8 * 3);
      return {
        type,
        playerId: view.getInt32(1),
        seed: view.getInt32(5),
        spawn: [view.getFloat64(9), view.getFloat64(17), view.getFloat64(25)],
      };
    case MessageType.ChunkData:
      if (view.byteLength < 1 + 4 + 4) throw new Error('청크 메시지가 너무 짧다');
      return {
        type,
        cx: view.getInt32(1),
        cz: view.getInt32(5),
        // 복사하지 않고 같은 버퍼를 가리키는 뷰다. decodeChunk가 블록 배열을 복사해 간다.
        bytes: new Uint8Array(buffer, 9),
      };
    case MessageType.BlockUpdate:
      expectLength(view, 1 + 4 * 3 + 1);
      return {
        type,
        x: view.getInt32(1),
        y: view.getInt32(5),
        z: view.getInt32(9),
        block: view.getUint8(13),
      };
    default:
      throw new Error(`알 수 없는 메시지 타입 0x${type.toString(16)}`);
  }
}

function expectLength(view: DataView, length: number) {
  if (view.byteLength !== length) {
    throw new Error(`메시지 0x${view.getUint8(0).toString(16)}의 길이가 ${view.byteLength}다 (${length}여야 한다)`);
  }
}

/**
 * @description 문자열을 [바이트 길이 u16][UTF-8 바이트]로 만드는 함수
 *
 * "가".length는 1이지만 UTF-8로는 3바이트다. JS 문자열 길이는 UTF-16 코드 단위 수라서
 * 길이 칸에는 반드시 인코딩한 뒤의 바이트 수를 넣어야 한다.
 */
function encodeString(text: string): Uint8Array {
  const utf8 = encoder.encode(text);
  if (utf8.length > 0xffff) throw new Error(`문자열이 너무 길다 (${utf8.length}바이트)`);
  const bytes = new Uint8Array(2 + utf8.length);
  new DataView(bytes.buffer).setUint16(0, utf8.length);
  bytes.set(utf8, 2);
  return bytes;
}
