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

  const bottom = (m: Float32Array) => mat4.transform(m, [0, -0.5, 0, 1]);
  const top = (m: Float32Array) => mat4.transform(m, [0, 0.5, 0, 1]);

  it('다리는 발 위치에 닿고, 몸통은 다리 위, 머리는 몸통 위에 이어진다', () => {
    const [torso, head, rightArm, , rightLeg, leftLeg] = playerBoxes(1, { position: [10, 20, 30], yaw: 0, pitch: 0 }).map(
      (b) => b.model,
    );

    // 행렬이 Float32Array라 f32로 반올림된다 (20 → 19.9999996). 정확히 같기를 기대하면 안 된다.
    for (const leg of [rightLeg, leftLeg]) expect(bottom(leg)[1]).toBeCloseTo(20, 5);
    expect(bottom(torso)[1]).toBeCloseTo(top(rightLeg)[1]);
    expect(bottom(head)[1]).toBeCloseTo(top(torso)[1]);
    // 팔은 어깨(몸통 꼭대기)에 매달린다
    expect(top(rightArm)[1]).toBeCloseTo(top(torso)[1]);
  });

  it('로컬 +X가 오른쪽이다 — 오른팔은 보는 방향의 오른쪽에 있다', () => {
    // yaw 0이면 -Z를 보므로 오른쪽은 +X
    const [, , rightArm, leftArm] = playerBoxes(1, { position: [0, 0, 0], yaw: 0, pitch: 0 }).map((b) => b.model);
    expect(top(rightArm)[0]).toBeGreaterThan(0);
    expect(top(leftArm)[0]).toBeLessThan(0);
  });

  it('걸을 때 팔다리는 관절을 축으로 흔들리고, 오른팔은 왼다리와 같은 쪽으로 간다', () => {
    const pose = { position: [0, 0, 0] as Vec3, yaw: 0, pitch: 0 };
    const standing = playerBoxes(1, pose).map((b) => b.model);
    // 걸은 거리가 보폭의 1/4이면 sin = 1, 가장 크게 흔든 순간이다
    const walking = playerBoxes(1, pose, { distance: 0.5, amount: 1 }).map((b) => b.model);
    const [, , rightArm, leftArm, rightLeg, leftLeg] = walking;

    // 관절(윗면 중심)은 그대로 있다
    for (let i = 2; i < 6; i++) {
      top(walking[i]).forEach((v, k) => expect(v).toBeCloseTo(top(standing[i])[k]));
    }
    // 서 있으면 팔다리 끝이 관절 바로 아래에 있다
    expect(bottom(standing[2])[2]).toBeCloseTo(0);
    // 앞은 -Z. 오른팔과 왼다리 끝이 같은 쪽, 왼팔과 오른다리가 반대쪽으로 간다
    const forward = (m: Float32Array) => -bottom(m)[2];
    expect(forward(rightArm)).toBeGreaterThan(0.1);
    expect(forward(leftLeg)).toBeGreaterThan(0.1);
    expect(forward(leftArm)).toBeLessThan(-0.1);
    expect(forward(rightLeg)).toBeLessThan(-0.1);
  });
});
