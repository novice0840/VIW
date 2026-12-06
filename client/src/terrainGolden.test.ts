import { describe, expect, it } from 'vitest';
import { Chunk } from './chunk';
import { Noise } from './noise';

/**
 * 서버(Kotlin)의 지형 생성이 이 TS 구현과 블록 하나까지 같은지 확인하기 위한 golden fixture
 *
 * 여러 시드·청크 좌표의 블록 배열 SHA-256을 파일 하나에 적는다. 서버의 TerrainGoldenTest가
 * 같은 파일을 읽어 Kotlin으로 생성한 청크의 해시와 비교한다.
 *
 * - 이 테스트: TS 생성 결과가 fixture와 다르면 실패한다 → 생성 규칙이 바뀌었다는 뜻
 * - 서버 테스트: Kotlin 생성 결과가 fixture와 다르면 실패한다 → 포팅이 어긋났다는 뜻
 *
 * 생성 규칙을 일부러 바꿨다면 `npm run gen:terrain-golden`으로 fixture를 다시 쓰고,
 * 서버 테스트가 통과하도록 Kotlin 쪽도 같이 고친다.
 */

// 서버 테스트가 classpath에서 읽을 수 있도록 서버의 test resources에 둔다. 경로는 이 파일 기준이다.
const GOLDEN_PATH = '../../server/src/test/resources/terrain-golden.txt';

// 32비트 경계값(최소·최대·-1)은 mulberry32의 `>>> 0`과 Math.imul의 넘침이 Kotlin과 같게 처리되는지 본다.
const SEEDS = [0, 1, -1, 42, 20261203, -2147483648, 2147483647];

// 음수 좌표는 Math.floor(x) & 255에서 음수 비트 연산을 거친다. 먼 좌표는 해시 곱셈이 크게 넘치는 경우다.
const CHUNKS: [number, number][] = [
  [0, 0],
  [-1, -1],
  [1, -1],
  [-1, 2],
  [7, -13],
  [-300, 451],
  [12345, -6789],
];

async function sha256Hex(bytes: Uint8Array): Promise<string> {
  // digest는 SharedArrayBuffer를 받지 않는다. blocks의 타입은 둘 다 될 수 있어서, 일반 ArrayBuffer로 복사해 넘긴다.
  const digest = await crypto.subtle.digest('SHA-256', new Uint8Array(bytes));
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('');
}

describe('지형 golden fixture', () => {
  it('TS 청크 생성 결과가 fixture와 같다', async () => {
    const lines = [
      '# 지형 생성 golden fixture — client/src/terrainGolden.test.ts가 만든다. 직접 고치지 않는다.',
      '# 다시 만들기: client에서 npm run gen:terrain-golden',
      '# seed cx cz sha256(blocks)',
    ];
    for (const seed of SEEDS) {
      const noise = new Noise(seed);
      for (const [cx, cz] of CHUNKS) {
        const chunk = Chunk.generate(cx, cz, noise);
        lines.push(`${seed} ${cx} ${cz} ${await sha256Hex(chunk.blocks)}`);
      }
    }
    // -u로 실행하면 파일을 새로 쓰고, 아니면 파일 내용과 비교한다.
    await expect(lines.join('\n') + '\n').toMatchFileSnapshot(GOLDEN_PATH);
  });
});
