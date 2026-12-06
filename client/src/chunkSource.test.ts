import { describe, expect, it } from 'vitest';
import { BlockType } from './block';
import { Chunk } from './chunk';
import { encodeChunk } from './chunkCodec';
import { RemoteChunkSource } from './chunkSource';
import { World } from './world';

function chunkBytes(cx: number, cz: number): Uint8Array {
  const chunk = new Chunk(cx, cz);
  chunk.setBlock(1, 2, 3, BlockType.Wood);
  return encodeChunk(chunk.blocks);
}

describe('RemoteChunkSource', () => {
  it('요청을 보내고, 응답이 오면 그 청크로 load가 끝난다', async () => {
    const requests: [number, number][] = [];
    const source = new RemoteChunkSource((cx, cz) => requests.push([cx, cz]));

    const loading = source.load(-2, 3);
    expect(requests).toEqual([[-2, 3]]);

    source.receive(-2, 3, chunkBytes(-2, 3));
    const chunk = await loading;
    expect([chunk.cx, chunk.cz]).toEqual([-2, 3]);
    expect(chunk.getBlock(1, 2, 3)).toBe(BlockType.Wood);
  });

  it('응답은 요청 순서와 상관없이 좌표로 짝지어진다', async () => {
    const source = new RemoteChunkSource(() => {});
    const a = source.load(0, 0);
    const b = source.load(1, 0);

    source.receive(1, 0, chunkBytes(1, 0));
    source.receive(0, 0, chunkBytes(0, 0));

    expect((await a).cx).toBe(0);
    expect((await b).cx).toBe(1);
  });

  it('연결이 끊기면 기다리던 요청이 모두 실패한다', async () => {
    const source = new RemoteChunkSource(() => {});
    const loading = source.load(0, 0);
    source.failAll(new Error('끊김'));
    await expect(loading).rejects.toThrow('끊김');
  });

  it('청크 바이트가 잘못됐으면 그 요청이 실패한다', async () => {
    const source = new RemoteChunkSource(() => {});
    const loading = source.load(0, 0);
    source.receive(0, 0, new Uint8Array([99]));
    await expect(loading).rejects.toThrow();
  });

  // World 입장에서는 로컬과 똑같이 동작한다 — ChunkSource를 바꿔 끼운 것만으로 서버 청크를 쓴다.
  it('World에 끼우면 서버에서 온 청크가 그대로 보인다', async () => {
    const source = new RemoteChunkSource((cx, cz) => {
      // 서버가 바로 응답했다고 치고, 이번 작업이 끝난 뒤에 도착시킨다
      queueMicrotask(() => source.receive(cx, cz, chunkBytes(cx, cz)));
    });
    const world = new World(source);
    await world.loadAround(0, 0, 0);
    expect(world.getBlock(1, 2, 3)).toBe(BlockType.Wood);
  });
});
