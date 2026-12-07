import { Chunk, chunkKey } from './chunk';
import { decodeChunk } from './chunkCodec';
import { Noise } from './noise';
import type { WorldStore } from './worldStore';

/**
 * @description World가 청크를 가져오는 곳
 *
 * World는 청크가 저장소에서 왔는지, 새로 생성됐는지, 서버에서 왔는지 모른다.
 * 싱글플레이는 LocalChunkSource, 서버 월드는 RemoteChunkSource를 끼운다.
 * 어느 쪽이든 결과가 늦게 도착할 수 있으므로 Promise를 돌려준다.
 */
export interface ChunkSource {
  load(cx: number, cz: number): Promise<Chunk>;
}

/**
 * @description 싱글플레이용 청크 출처 — 저장된 청크는 불러오고, 없으면 시드로 생성한다
 *
 * 지형 생성은 결정론적이라 플레이어가 수정한 청크만 저장돼 있다. 어떤 청크가 저장돼
 * 있는지는 월드를 열 때 키 목록으로 한 번에 읽어 두어, 저장되지 않은 청크마다
 * IndexedDB에 "있나요?"를 묻지 않고 바로 생성한다.
 */
export class LocalChunkSource implements ChunkSource {
  private readonly noise: Noise;

  /**
   * @param store null이면 저장소 없이(IndexedDB를 쓸 수 없는 환경) 생성만 한다
   * @param savedKeys 저장소에 있는 청크의 chunkKey 목록
   */
  private constructor(
    seed: number,
    private readonly store: WorldStore | null,
    private readonly worldId: string,
    private readonly savedKeys: Set<string>,
  ) {
    this.noise = new Noise(seed);
  }

  static async create(seed: number, store: WorldStore | null, worldId: string): Promise<LocalChunkSource> {
    const coords = store ? await store.listChunkCoords(worldId) : [];
    const savedKeys = new Set(coords.map(([cx, cz]) => chunkKey(cx, cz)));
    return new LocalChunkSource(seed, store, worldId, savedKeys);
  }

  async load(cx: number, cz: number): Promise<Chunk> {
    if (this.store && this.savedKeys.has(chunkKey(cx, cz))) {
      const bytes = await this.store.loadChunk(this.worldId, cx, cz);
      if (bytes) return new Chunk(cx, cz, decodeChunk(bytes));
    }
    return Chunk.generate(cx, cz, this.noise);
  }
}

interface PendingChunk {
  resolve: (chunk: Chunk) => void;
  reject: (err: unknown) => void;
}

/**
 * @description 서버 월드용 청크 출처 — 서버에 요청하고, 응답이 오면 Promise를 풀어 준다
 *
 * 요청과 응답이 서로 다른 시점에 따로 일어난다. load는 요청을 보내고 Promise를 맡겨 두기만 하고,
 * 응답(ChunkData)은 나중에 메시지 처리 쪽이 receive로 넘겨준다. 그 사이를 (cx, cz) 키로 잇는다.
 *
 * WebSocket을 직접 알지 않고 요청 함수만 받는다. 그래서 테스트에서는 서버 없이 바로 쓸 수 있다.
 */
export class RemoteChunkSource implements ChunkSource {
  private readonly pending = new Map<string, PendingChunk>();

  /**
   * @param request 서버에 청크를 요청하는 함수 (ChunkRequest 전송)
   */
  constructor(private readonly request: (cx: number, cz: number) => void) {}

  load(cx: number, cz: number): Promise<Chunk> {
    return new Promise((resolve, reject) => {
      this.pending.set(chunkKey(cx, cz), { resolve, reject });
      this.request(cx, cz);
    });
  }

  /**
   * @description 서버가 보낸 청크를 기다리던 load에 넘기는 함수
   *
   * 요청하지 않은 청크는 버린다. World는 load로 받은 청크만 들고 있으므로, 여기서 넘길 곳이 없다.
   */
  receive(cx: number, cz: number, bytes: Uint8Array) {
    const key = chunkKey(cx, cz);
    const waiting = this.pending.get(key);
    if (!waiting) return;
    this.pending.delete(key);
    try {
      waiting.resolve(new Chunk(cx, cz, decodeChunk(bytes)));
    } catch (err) {
      waiting.reject(err);
    }
  }

  /**
   * @description 기다리는 요청을 모두 실패시키는 함수 — 연결이 끊겨 응답이 다시는 오지 않을 때 부른다
   */
  failAll(reason: unknown) {
    for (const waiting of this.pending.values()) waiting.reject(reason);
    this.pending.clear();
  }
}
