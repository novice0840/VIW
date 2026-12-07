import { mat4, type Mat4, type Vec3 } from './math';
import type { Pose } from './protocol';

// 플레이어 박스 모델의 치수 (블록 단위). 충돌 상자(player.ts: 폭 0.6, 키 1.8)와 크기를 맞춘다.
const BODY_WIDTH = 0.6;
const BODY_DEPTH = 0.3;
const BODY_HEIGHT = 1.3;
const HEAD_SIZE = 0.5;

/** 닉네임 라벨을 띄울 높이 (발 기준). 머리 위로 살짝 띄운다. */
export const NAME_TAG_HEIGHT = BODY_HEIGHT + HEAD_SIZE + 0.25;

// 머리: 앞면은 얼굴(피부색), 나머지는 머리카락 색. 앞면 색이 달라야 어디를 보는지 보인다.
const SKIN: Vec3 = [0.87, 0.7, 0.55];
const HAIR: Vec3 = [0.3, 0.2, 0.12];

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
 * @description 플레이어 한 명을 이루는 박스들 (몸통, 머리)
 *
 * 행렬은 오른쪽부터 적용된다. 몸통: 단위 큐브를 몸통 크기로 늘리고(S) → yaw만큼 돌리고(Ry) → 발 위치로 옮긴다(T).
 * 머리는 목을 축으로 고개를 숙이고 들어야 해서, 큐브를 목 위로 올려 둔 뒤(T) 돌린다. 먼저 옮기고 돌리면
 * 회전 중심이 큐브 중심이 아니라 목이 된다.
 */
export function playerBoxes(id: number, pose: Pose): BoxInstance[] {
  const [x, y, z] = pose.position;
  const turn = mat4.rotationY(pose.yaw);
  const shirt = playerColor(id);

  const body = [
    mat4.translation(x, y + BODY_HEIGHT / 2, z),
    turn,
    mat4.scaling(BODY_WIDTH, BODY_HEIGHT, BODY_DEPTH),
  ].reduce(mat4.multiply);

  const head = [
    mat4.translation(x, y + BODY_HEIGHT, z), // 목
    turn,
    mat4.rotationX(pose.pitch),
    mat4.translation(0, HEAD_SIZE / 2, 0), // 목 위로 머리 반 칸
    mat4.scaling(HEAD_SIZE, HEAD_SIZE, HEAD_SIZE),
  ].reduce(mat4.multiply);

  return [
    { model: body, color: shirt, frontColor: shirt },
    { model: head, color: HAIR, frontColor: SKIN },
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
