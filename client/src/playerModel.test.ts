import { describe, expect, it } from 'vitest';
import { mat4, vec3, type Vec3 } from './math';
import { CUBE_FLOATS_PER_VERTEX, buildUnitCube, playerBoxes } from './playerModel';
import { Player } from './player';

describe('buildUnitCube', () => {
  const cube = buildUnitCube();
  const vertex = (i: number): { pos: Vec3; normal: Vec3 } => {
    const at = i * CUBE_FLOATS_PER_VERTEX;
    return {
      pos: [cube[at], cube[at + 1], cube[at + 2]],
      normal: [cube[at + 3], cube[at + 4], cube[at + 5]],
    };
  };

  it('면 6개 × 삼각형 2개 = 정점 36개이고, 모든 좌표가 ±0.5다', () => {
    expect(cube.length / CUBE_FLOATS_PER_VERTEX).toBe(36);
    for (let i = 0; i < 36; i++) {
      for (const c of vertex(i).pos) expect(Math.abs(c)).toBe(0.5);
    }
  });

  // back-face culling이 켜져 있어서 감김 방향이 틀리면 그 면은 안쪽에서만 보이고 바깥에서는 사라진다.
  it('모든 삼각형이 바깥에서 볼 때 반시계 방향이다 (두 변의 외적이 법선 방향)', () => {
    for (let t = 0; t < 12; t++) {
      const [a, b, c] = [0, 1, 2].map((k) => vertex(t * 3 + k));
      const cross = vec3.cross(vec3.sub(b.pos, a.pos), vec3.sub(c.pos, a.pos));
      expect(vec3.dot(vec3.normalize(cross), a.normal)).toBeCloseTo(1);
    }
  });
});

describe('playerBoxes', () => {
  // 머리 앞면(로컬 -Z)이 실제로 그 플레이어가 보는 방향을 향해야 "어디를 보는지"가 맞게 보인다.
  // Player.getForward와 같은 yaw·pitch 약속인지 확인한다.
  it.each([
    [0, 0],
    [Math.PI / 2, 0],
    [1.2, 0.6],
    [-2.5, -1.1],
  ])('yaw %d, pitch %d일 때 머리 앞면이 Player.getForward와 같은 방향이다', (yaw, pitch) => {
    const [, head] = playerBoxes(1, { position: [0, 0, 0], yaw, pitch });
    const [x, y, z] = mat4.transform(head.model, [0, 0, -1, 0]);

    const player = new Player();
    player.yaw = yaw;
    player.pitch = pitch;
    const expected = player.getForward();

    const actual = vec3.normalize([x, y, z]);
    actual.forEach((v, i) => expect(v).toBeCloseTo(expected[i]));
  });

  it('몸통은 발 위치에서 시작해 머리까지 이어진다', () => {
    const [body, head] = playerBoxes(1, { position: [10, 20, 30], yaw: 0, pitch: 0 });
    const bodyBottom = mat4.transform(body.model, [0, -0.5, 0, 1]);
    const bodyTop = mat4.transform(body.model, [0, 0.5, 0, 1]);
    const headBottom = mat4.transform(head.model, [0, -0.5, 0, 1]);

    // 행렬이 Float32Array라 f32로 반올림된다 (20 → 19.9999996). 정확히 같기를 기대하면 안 된다.
    [10, 20, 30].forEach((v, i) => expect(bodyBottom[i]).toBeCloseTo(v, 5));
    expect(headBottom[1]).toBeCloseTo(bodyTop[1]);
  });
});
