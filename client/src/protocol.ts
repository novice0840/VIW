import type { BlockType } from './block';
import type { Vec3 } from './math';

// 서버와 주고받는 바이너리 메시지. server/.../net/Protocol.kt와 바이트 하나까지 같아야 한다.
//
// 메시지 하나 = WebSocket 바이너리 메시지 하나 = [타입 1바이트][내용]
// TCP는 바이트 스트림이라 send 단위가 받는 쪽에서 붙거나 잘린다. WebSocket은 그 위에 길이를 담은
// 프레임을 얹어 보낸 단위 그대로 메시지를 넘겨주므로, 우리 프로토콜은 길이 헤더 없이 메시지 끝이 곧 끝이다.
// 큰 메시지는 여러 프레임으로 쪼개질 수 있지만, 브라우저의 message 이벤트와 서버 핸들러 모두
// 조각을 합친 완성된 메시지를 넘겨준다.
//
// 숫자는 빅엔디언이다. DataView의 get/set은 littleEndian 인자를 생략하면 빅엔디언이고,
// Java ByteBuffer도 기본이 빅엔디언이라 양쪽 다 따로 설정할 필요가 없다.
// (반대로 Float32Array 같은 TypedArray는 CPU의 바이트 순서 — 대개 리틀엔디언 — 를 따른다.)
// - i32: 4바이트 부호 있는 정수 / f32·f64: 4·8바이트 IEEE 754 / u8·u16: 부호 없는 1·2바이트
// - 문자열: [UTF-8 바이트 길이 u16][UTF-8 바이트]. 길이는 string.length가 아니라 바이트 수다.
// - 포즈: [발 위치 x, y, z f64][yaw f32][pitch f32] = 32바이트
// - 플레이어 정보: [id i32][닉네임 문자열][포즈]

// 메시지 타입 바이트. 방향마다 enum을 나눠, 쓰는 곳에서 누가 보내는 메시지인지 이름으로 드러나게 한다.
// enum은 저마다 고유한 타입이라, 서버 메시지를 고르는 switch에 클라이언트 타입을 넣으면 컴파일 에러가 난다.

/** 클라이언트 → 서버 (0x01–0x7f) */
export const enum ClientMessageType {
  Join = 0x01,
  ChunkRequest = 0x02,
  SetBlock = 0x03,
  Move = 0x04,
}

/** 서버 → 클라이언트 (0x81–0xff) */
export const enum ServerMessageType {
  Welcome = 0x81,
  ChunkData = 0x82,
  BlockUpdate = 0x83,
  PlayerJoin = 0x84,
  PlayerLeave = 0x85,
  PlayerState = 0x86,
}

/** 플레이어가 서 있는 곳(발 위치)과 보는 방향 */
export interface Pose {
  position: Vec3;
  yaw: number;
  pitch: number;
}

export interface PlayerInfo {
  id: number;
  nickname: string;
  pose: Pose;
}

export interface Welcome {
  type: ServerMessageType.Welcome;
  playerId: number;
  seed: number;
  /** 내가 시작할 발 위치와 시선. 이 닉네임으로 저장된 자리가 있으면 그곳, 처음이면 스폰 기둥 위다 */
  pose: Pose;
  /** 이미 이 월드에 있던 다른 플레이어들 */
  others: PlayerInfo[];
}

export interface ChunkData {
  type: ServerMessageType.ChunkData;
  cx: number;
  cz: number;
  /** chunkCodec 형식의 청크 바이트 — decodeChunk로 읽는다 */
  bytes: Uint8Array;
}

export interface BlockUpdate {
  type: ServerMessageType.BlockUpdate;
  x: number;
  y: number;
  z: number;
  block: BlockType;
}

export interface PlayerJoin {
  type: ServerMessageType.PlayerJoin;
  player: PlayerInfo;
}

export interface PlayerLeave {
  type: ServerMessageType.PlayerLeave;
  id: number;
}

export interface PlayerState {
  type: ServerMessageType.PlayerState;
  id: number;
  pose: Pose;
}

export type ServerMessage = Welcome | ChunkData | BlockUpdate | PlayerJoin | PlayerLeave | PlayerState;

const POSE_SIZE = 8 * 3 + 4 * 2;

const encoder = new TextEncoder();
// fatal: 잘못된 UTF-8을 �로 바꾸고 넘어가지 않고 예외를 던진다.
const decoder = new TextDecoder('utf-8', { fatal: true });

export function encodeJoin(nickname: string, worldId: string): Uint8Array {
  const name = encodeString(nickname);
  const world = encodeString(worldId);
  const bytes = new Uint8Array(1 + name.length + world.length);
  bytes[0] = ClientMessageType.Join;
  bytes.set(name, 1);
  bytes.set(world, 1 + name.length);
  return bytes;
}

export function encodeChunkRequest(cx: number, cz: number): Uint8Array {
  const view = new DataView(new ArrayBuffer(1 + 4 + 4));
  view.setUint8(0, ClientMessageType.ChunkRequest);
  view.setInt32(1, cx);
  view.setInt32(5, cz);
  return new Uint8Array(view.buffer);
}

export function encodeSetBlock(x: number, y: number, z: number, block: BlockType): Uint8Array {
  const view = new DataView(new ArrayBuffer(1 + 4 * 3 + 1));
  view.setUint8(0, ClientMessageType.SetBlock);
  view.setInt32(1, x);
  view.setInt32(5, y);
  view.setInt32(9, z);
  view.setUint8(13, block);
  return new Uint8Array(view.buffer);
}

export function encodeMove(pose: Pose): Uint8Array {
  const view = new DataView(new ArrayBuffer(1 + POSE_SIZE));
  view.setUint8(0, ClientMessageType.Move);
  view.setFloat64(1, pose.position[0]);
  view.setFloat64(9, pose.position[1]);
  view.setFloat64(17, pose.position[2]);
  // f32로 줄어든다. 각도는 화면에 그리는 용도라 이 정도 정밀도면 충분하다.
  view.setFloat32(25, pose.yaw);
  view.setFloat32(29, pose.pitch);
  return new Uint8Array(view.buffer);
}

/**
 * @description 서버가 보낸 바이트를 메시지로 읽는 함수
 * @throws 모르는 타입이거나 길이가 맞지 않으면 — 서버와 클라이언트의 형식이 다르다는 뜻이다
 */
export function decodeServerMessage(buffer: ArrayBuffer): ServerMessage {
  const r = new Reader(buffer);
  const type = r.u8();
  let message: ServerMessage;

  switch (type) {
    case ServerMessageType.Welcome: {
      const playerId = r.i32();
      const seed = r.i32();
      const pose = r.pose();
      const others = Array.from({ length: r.u16() }, () => r.playerInfo());
      message = { type, playerId, seed, pose, others };
      break;
    }
    case ServerMessageType.ChunkData:
      // 나머지 바이트 전부가 청크다. 복사하지 않고 같은 버퍼를 가리키는 뷰라, decodeChunk가 블록 배열을 복사해 간다.
      message = { type, cx: r.i32(), cz: r.i32(), bytes: r.rest() };
      break;
    case ServerMessageType.BlockUpdate:
      message = { type, x: r.i32(), y: r.i32(), z: r.i32(), block: r.u8() };
      break;
    case ServerMessageType.PlayerJoin:
      message = { type, player: r.playerInfo() };
      break;
    case ServerMessageType.PlayerLeave:
      message = { type, id: r.i32() };
      break;
    case ServerMessageType.PlayerState:
      message = { type, id: r.i32(), pose: r.pose() };
      break;
    default:
      throw new Error(`알 수 없는 메시지 타입 0x${type.toString(16)}`);
  }

  // 남는 바이트가 있으면 양쪽이 서로 다른 형식을 쓰고 있다는 뜻이다. 조용히 넘어가지 않는다.
  r.end();
  return message;
}

/**
 * @description 바이트를 앞에서부터 차례로 읽는 도구 — 읽은 만큼 위치(offset)가 앞으로 간다
 *
 * 닉네임처럼 길이가 정해지지 않은 필드가 끼면 뒤 필드의 위치를 미리 정할 수 없다.
 * 그래서 고정 오프셋(getInt32(9)) 대신 "지금까지 읽은 곳"을 따라간다.
 * 범위를 넘어 읽으면 DataView가 RangeError를 던진다 — 메시지가 중간에 끊겼다는 뜻이다.
 *
 * 객체 리터럴 안의 r.i32(), r.i32()처럼 한 식에서 여러 번 읽어도 된다.
 * JS는 속성과 인자를 왼쪽부터 차례로 계산한다고 명세가 보장한다.
 */
class Reader {
  private readonly view: DataView;
  private offset = 0;

  constructor(private readonly buffer: ArrayBuffer) {
    this.view = new DataView(buffer);
  }

  u8(): number {
    return this.view.getUint8(this.advance(1));
  }

  u16(): number {
    return this.view.getUint16(this.advance(2));
  }

  i32(): number {
    return this.view.getInt32(this.advance(4));
  }

  f32(): number {
    return this.view.getFloat32(this.advance(4));
  }

  f64(): number {
    return this.view.getFloat64(this.advance(8));
  }

  string(): string {
    const length = this.u16();
    const start = this.advance(length);
    if (start + length > this.buffer.byteLength) throw new RangeError('문자열이 메시지 밖으로 넘친다');
    return decoder.decode(new Uint8Array(this.buffer, start, length));
  }

  pose(): Pose {
    return { position: [this.f64(), this.f64(), this.f64()], yaw: this.f32(), pitch: this.f32() };
  }

  playerInfo(): PlayerInfo {
    return { id: this.i32(), nickname: this.string(), pose: this.pose() };
  }

  /** 남은 바이트 전부 (복사하지 않은 뷰) */
  rest(): Uint8Array {
    const bytes = new Uint8Array(this.buffer, this.offset);
    this.offset = this.buffer.byteLength;
    return bytes;
  }

  end() {
    const left = this.buffer.byteLength - this.offset;
    if (left !== 0) throw new Error(`메시지 끝에 ${left}바이트가 남았다`);
  }

  /** 지금 위치를 돌려주고 size만큼 앞으로 간다 */
  private advance(size: number): number {
    const at = this.offset;
    this.offset += size;
    return at;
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
