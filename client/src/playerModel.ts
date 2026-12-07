import { mat4, type Mat4, type Vec3 } from './math';
import type { Pose } from './protocol';

// 플레이어 모델의 치수 (블록 단위). 키를 충돌 상자(player.ts: 키 1.8)에 맞추고, 32칸으로 나눠
// 머리 8 · 몸통 12 · 다리 12칸을 준다. 팔과 다리는 굵기 4칸, 몸통은 폭 8 · 두께 4칸이다.
// 팔까지 더한 어깨 폭(16칸 = 0.9)은 충돌 상자(0.6)보다 넓지만, 보이는 모양이라 맞출 필요는 없다.
const UNIT = 1.8 / 32;
const HEAD_SIZE = 8 * UNIT;
const TORSO_WIDTH = 8 * UNIT;
const TORSO_HEIGHT = 12 * UNIT;
const TORSO_DEPTH = 4 * UNIT;
const LIMB_SIZE = 4 * UNIT; // 팔다리의 폭과 두께
const LIMB_LENGTH = 12 * UNIT;
const HIP_HEIGHT = LIMB_LENGTH;
const NECK_HEIGHT = HIP_HEIGHT + TORSO_HEIGHT;

/** 닉네임 라벨을 띄울 높이 (발 기준). 머리 위로 살짝 띄운다. */
export const NAME_TAG_HEIGHT = NECK_HEIGHT + HEAD_SIZE + 0.25;

// 머리: 앞면은 얼굴(피부색), 나머지는 머리카락 색. 앞면 색이 달라야 어디를 보는지 보인다.
const SKIN: Vec3 = [0.87, 0.7, 0.55];
const HAIR: Vec3 = [0.3, 0.2, 0.12];
const PANTS: Vec3 = [0.24, 0.22, 0.2];

// 걷기 애니메이션: 팔다리를 앞뒤로 흔든다.
/** 팔다리가 한 번 앞으로 갔다가 돌아오는 동안 걷는 거리 (블록). 발걸음 두 번이다. */
const STRIDE_LENGTH = 2;
/** 팔다리를 가장 크게 흔들 때의 각도 (라디안, 약 46°) */
const MAX_SWING = 0.8;

// 정점 하나 = position(3) + normal(3)
export const CUBE_FLOATS_PER_VERTEX = 6;

/**
 * 박스 하나를 그리는 데 필요한 인스턴스 데이터
 * @property model 단위 큐브(-0.5–0.5)를 월드의 박스로 옮기는 행렬 (크기 → 회전 → 이동)
 * @property frontColor 로컬 -Z 면(앞면)의 색
 */
export interface BoxInstance {
  model: Mat4;
  color: Vec3;
  frontColor: Vec3;
}

// 면마다 법선 n과, 면 위의 두 축 u, v. u × v = n이 되게 골랐다.
// 그러면 아래에서 만드는 네 꼭짓점이 바깥에서 볼 때 반시계 방향이라, back-face culling에 앞면으로 남는다.
const FACES: { n: Vec3; u: Vec3; v: Vec3 }[] = [
  { n: [1, 0, 0], u: [0, 1, 0], v: [0, 0, 1] },
  { n: [-1, 0, 0], u: [0, 0, 1], v: [0, 1, 0] },
  { n: [0, 1, 0], u: [0, 0, 1], v: [1, 0, 0] },
  { n: [0, -1, 0], u: [1, 0, 0], v: [0, 0, 1] },
  { n: [0, 0, 1], u: [1, 0, 0], v: [0, 1, 0] },
  { n: [0, 0, -1], u: [0, 1, 0], v: [1, 0, 0] },
];

/**
 * @description 원점 중심, 한 변 1인 큐브의 정점 (면 6개 × 삼각형 2개 × 정점 3개 = 36개)
 *
 * 모든 박스가 이 정점 버퍼 하나를 같이 쓰고, 박스마다 다른 것(행렬, 색)은 인스턴스 버퍼로 넘긴다.
 * 법선을 정점마다 넣는 이유: 꼭짓점 하나를 세 면이 공유하지만 면마다 법선이 달라서 정점을 따로 둬야 한다.
 */
export function buildUnitCube(): Float32Array {
  const out: number[] = [];
  for (const { n, u, v } of FACES) {
    // 면 중심 c = n × 0.5, 꼭짓점 = c ± u × 0.5 ± v × 0.5
    const corner = (su: number, sv: number): number[] => [
      (n[0] + su * u[0] + sv * v[0]) * 0.5,
      (n[1] + su * u[1] + sv * v[1]) * 0.5,
      (n[2] + su * u[2] + sv * v[2]) * 0.5,
    ];
    const c0 = corner(-1, -1);
    const c1 = corner(1, -1);
    const c2 = corner(1, 1);
    const c3 = corner(-1, 1);
    for (const p of [c0, c1, c2, c0, c2, c3]) out.push(...p, ...n);
  }
  return new Float32Array(out);
}

/**
 * 걷는 모습. RemotePlayers가 보간된 위치의 변화로 계산한다.
 * @property distance 지금까지 걸은 수평 거리. 팔다리가 흔들리는 위상이 된다.
 * @property amount 흔드는 정도 (0 = 서 있음, 1 = 걷는 속도 이상)
 */
export interface Walk {
  distance: number;
  amount: number;
}

const STANDING: Walk = { distance: 0, amount: 0 };

/**
 * @description 플레이어 한 명을 이루는 박스들 (머리, 몸통, 팔 둘, 다리 둘)
 *
 * 행렬은 오른쪽부터 적용된다. 모든 부위는 공통으로 "yaw만큼 돌리고(Ry) → 발 위치로 옮긴다(T)"를 거치고,
 * 그 오른쪽에 부위마다 몸 안에서의 자리와 관절 회전이 붙는다.
 *
 * 관절이 있는 부위(머리, 팔, 다리)는 같은 모양을 따른다:
 *   T(관절 위치) · R(관절 각도) · T(관절에서 부위 중심까지) · S(부위 크기)
 * 큐브를 먼저 관절에서 떨어진 자리로 옮긴 뒤 돌려야 회전 중심이 큐브 중심이 아니라 관절(목, 어깨, 엉덩이)이 된다.
 */
export function playerBoxes(id: number, pose: Pose, walk: Walk = STANDING): BoxInstance[] {
  const [x, y, z] = pose.position;
  const root = mat4.multiply(mat4.translation(x, y, z), mat4.rotationY(pose.yaw));
  const place = (...rest: Mat4[]): Mat4 => [root, ...rest].reduce(mat4.multiply);
  const shirt = playerColor(id);
  const sleeve: Vec3 = [shirt[0] * 0.8, shirt[1] * 0.8, shirt[2] * 0.8];

  // 팔다리 하나를 관절에서 아래로 매단다. 각도가 양수면 아래를 향한 팔다리 끝이 앞(-Z)으로 간다.
  const limb = (jointX: number, jointY: number, angle: number): Mat4 =>
    place(
      mat4.translation(jointX, jointY, 0),
      mat4.rotationX(angle),
      mat4.translation(0, -LIMB_LENGTH / 2, 0),
      mat4.scaling(LIMB_SIZE, LIMB_LENGTH, LIMB_SIZE),
    );

  // 걸을 때 오른팔은 왼다리와, 왼팔은 오른다리와 같이 앞으로 나간다.
  const swing = Math.sin((walk.distance / STRIDE_LENGTH) * Math.PI * 2) * MAX_SWING * walk.amount;
  const side = (TORSO_WIDTH + LIMB_SIZE) / 2; // 어깨: 몸통 옆에 팔 굵기 반만큼 바깥
  const hip = LIMB_SIZE / 2; // 다리: 몸통 아래에 두 개가 나란히

  const torso = place(
    mat4.translation(0, HIP_HEIGHT + TORSO_HEIGHT / 2, 0),
    mat4.scaling(TORSO_WIDTH, TORSO_HEIGHT, TORSO_DEPTH),
  );
  const head = place(
    mat4.translation(0, NECK_HEIGHT, 0),
    mat4.rotationX(pose.pitch),
    mat4.translation(0, HEAD_SIZE / 2, 0),
    mat4.scaling(HEAD_SIZE, HEAD_SIZE, HEAD_SIZE),
  );

  // 로컬 +X가 오른쪽이다 (앞이 -Z, 위가 +Y인 오른손 좌표계).
  return [
    { model: torso, color: shirt, frontColor: shirt },
    { model: head, color: HAIR, frontColor: SKIN },
    { model: limb(side, NECK_HEIGHT, swing), color: sleeve, frontColor: sleeve }, // 오른팔
    { model: limb(-side, NECK_HEIGHT, -swing), color: sleeve, frontColor: sleeve }, // 왼팔
    { model: limb(hip, HIP_HEIGHT, -swing), color: PANTS, frontColor: PANTS }, // 오른다리
    { model: limb(-hip, HIP_HEIGHT, swing), color: PANTS, frontColor: PANTS }, // 왼다리
  ];
}

/**
 * @description 플레이어 id마다 다른 옷 색
 *
 * 색상환을 황금각(약 137.5°)씩 돌며 고른다. 연속된 id끼리 색이 멀리 떨어져 몇 명이 모여도 구분된다.
 */
export function playerColor(id: number): Vec3 {
  const hue = (id * 137.508) % 360;
  return hslToRgb(hue, 0.55, 0.5);
}

function hslToRgb(h: number, s: number, l: number): Vec3 {
  const k = (n: number) => (n + h / 30) % 12;
  const a = s * Math.min(l, 1 - l);
  const f = (n: number) => l - a * Math.max(-1, Math.min(k(n) - 3, Math.min(9 - k(n), 1)));
  return [f(0), f(8), f(4)];
}
