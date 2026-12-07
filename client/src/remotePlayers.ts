import type { Vec3 } from './math';
import type { Walk } from './playerModel';
import type { PlayerInfo, Pose } from './protocol';

/** 내 위치를 서버에 보내는 간격. 초당 20번이다. */
export const SEND_INTERVAL_MS = 50;

/**
 * 다른 플레이어를 실제보다 이만큼 늦게 그린다
 *
 * 위치는 50ms마다 띄엄띄엄 오고, 네트워크 사정에 따라 도착 간격도 들쭉날쭉하다. 받은 위치를 바로 그리면
 * 50ms 동안 멈춰 있다가 순간 이동하는 걸 반복한다. 조금 늦게 그리면 "지금 그릴 시각"의 앞뒤 위치를
 * 이미 받아 둔 상태라 그 사이를 보간할 수 있다. 전송 간격의 두 배를 두면 하나가 늦게 와도 버틴다.
 *
 * 대가는 지연이다. 다른 플레이어는 항상 100ms(+ 네트워크 지연) 전의 모습으로 보인다.
 */
export const INTERPOLATION_DELAY_MS = SEND_INTERVAL_MS * 2;

/** 이 속도(블록/초, player.ts의 걷기 속도) 이상이면 팔다리를 끝까지 흔든다 */
const FULL_SWING_SPEED = 6;
/** 흔드는 정도가 목표값을 따라가는 빠르기 (1/초). 클수록 멈추고 출발할 때 빨리 반응한다. */
const SWING_RESPONSE = 10;

interface Snapshot {
  /** 받은 시각 (performance.now 기준, ms) */
  time: number;
  pose: Pose;
}

/** 이번 프레임에 그릴 다른 플레이어 한 명 */
export interface RemotePlayerView {
  id: number;
  nickname: string;
  pose: Pose;
  walk: Walk;
}

interface RemotePlayer {
  id: number;
  nickname: string;
  // 시간 순으로 쌓인 위치. 그릴 시각보다 오래된 것은 버린다.
  snapshots: Snapshot[];
  walk: Walk;
  // 직전 sample에서 그린 위치와 시각. 프레임 사이에 움직인 거리로 걷는 모습을 만든다.
  lastPosition: Vec3 | null;
  lastSampleAt: number;
}

/**
 * @description 같은 월드의 다른 플레이어들 — 받은 위치를 쌓아 두고, 그릴 시각의 위치를 보간해 돌려준다
 *
 * 시각은 서버가 보낸 시각이 아니라 이 클라이언트가 받은 시각을 쓴다. 서버와 시계를 맞출 필요가 없고,
 * 도착 간격이 흔들리는 정도는 INTERPOLATION_DELAY_MS가 흡수한다.
 */
export class RemotePlayers {
  private readonly players = new Map<number, RemotePlayer>();

  add(info: PlayerInfo, now: number) {
    this.players.set(info.id, {
      id: info.id,
      nickname: info.nickname,
      snapshots: [{ time: now, pose: info.pose }],
      walk: { distance: 0, amount: 0 },
      lastPosition: null,
      lastSampleAt: now,
    });
  }

  remove(id: number) {
    this.players.delete(id);
  }

  clear() {
    this.players.clear();
  }

  /**
   * @description 새로 받은 위치를 쌓는 함수
   *
   * 클라이언트는 움직일 때만 위치를 보낸다. 오래 서 있다가 움직이기 시작하면 직전 스냅샷이 몇 초 전이다.
   * 그 둘 사이를 보간하면 그릴 시각(100ms 전)이 이미 구간의 끝 근처라 새 위치로 거의 순간 이동한다.
   * 그래서 공백이 길면 "직전 위치에 바로 전 전송 주기까지 서 있었다"는 스냅샷을 하나 끼워 넣는다.
   */
  push(id: number, pose: Pose, now: number) {
    const player = this.players.get(id);
    if (!player) return;
    const last = player.snapshots[player.snapshots.length - 1];
    if (last && now - last.time > SEND_INTERVAL_MS * 2) {
      player.snapshots.push({ time: now - SEND_INTERVAL_MS, pose: last.pose });
    }
    player.snapshots.push({ time: now, pose });
  }

  /**
   * @description now 기준으로 그릴 모습을 돌려주는 함수 — 실제로는 INTERPOLATION_DELAY_MS 전의 모습이다
   */
  sample(now: number): RemotePlayerView[] {
    const renderTime = now - INTERPOLATION_DELAY_MS;
    const views: RemotePlayerView[] = [];
    for (const player of this.players.values()) {
      const s = player.snapshots;
      // 그릴 시각 이전 스냅샷은 바로 앞 하나만 있으면 된다. 더 오래된 것은 다시 쓸 일이 없다.
      while (s.length >= 2 && s[1].time <= renderTime) s.shift();
      const pose = poseAt(s, renderTime);
      updateWalk(player, pose.position, now);
      views.push({ id: player.id, nickname: player.nickname, pose, walk: { ...player.walk } });
    }
    return views;
  }
}

/**
 * @description 직전 프레임과 이번 프레임에 그린 위치의 차이로 걷는 모습을 갱신하는 함수
 *
 * 서버는 위치만 보내고 "걷는 중"이라는 정보는 보내지 않는다. 보간된 위치가 얼마나 움직였는지로 알아낸다.
 * - distance: 수평으로 움직인 거리를 계속 더한다. 팔다리 위상이 걸은 거리에 묶여서, 빨리 걸으면 빨리 흔든다.
 * - amount: 속도로 정한 목표값을 바로 쓰지 않고 조금씩 따라가게 한다. 위치가 50ms 간격으로 오므로
 *   프레임마다 속도가 들쭉날쭉한데, 그대로 쓰면 팔다리가 떨린다. 멈출 때도 팔이 툭 내려오지 않고 부드럽게 돌아온다.
 *   위아래 움직임은 빼서, 떨어지거나 점프할 때는 흔들지 않는다.
 */
function updateWalk(player: RemotePlayer, position: Vec3, now: number) {
  const dt = (now - player.lastSampleAt) / 1000;
  player.lastSampleAt = now;
  const last = player.lastPosition;
  player.lastPosition = position;
  if (!last || dt <= 0) return;

  const moved = Math.hypot(position[0] - last[0], position[2] - last[2]);
  const target = Math.min(1, moved / dt / FULL_SWING_SPEED);
  player.walk.distance += moved;
  player.walk.amount += (target - player.walk.amount) * Math.min(1, dt * SWING_RESPONSE);
}

/**
 * @description 시간 순 스냅샷에서 time 시각의 포즈를 구하는 함수
 *
 * time이 처음보다 이르면 처음 포즈, 마지막보다 늦으면 마지막 포즈에 멈춘다. 마지막 이후를 속도로 예측(외삽)하면
 * 멈춘 사람이 앞으로 미끄러지다 되돌아오는 일이 생겨서 하지 않는다.
 */
function poseAt(snapshots: Snapshot[], time: number): Pose {
  const first = snapshots[0];
  if (time <= first.time) return first.pose;
  for (let i = 0; i < snapshots.length - 1; i++) {
    const a = snapshots[i];
    const b = snapshots[i + 1];
    if (time < b.time) return lerpPose(a.pose, b.pose, (time - a.time) / (b.time - a.time));
  }
  return snapshots[snapshots.length - 1].pose;
}

function lerpPose(a: Pose, b: Pose, t: number): Pose {
  const position: Vec3 = [
    a.position[0] + (b.position[0] - a.position[0]) * t,
    a.position[1] + (b.position[1] - a.position[1]) * t,
    a.position[2] + (b.position[2] - a.position[2]) * t,
  ];
  return { position, yaw: lerpAngle(a.yaw, b.yaw, t), pitch: a.pitch + (b.pitch - a.pitch) * t };
}

/**
 * @description 각도를 짧은 쪽으로 돌며 보간하는 함수
 *
 * yaw는 0–2π로 감싸서 오므로 350°에서 10°로 가는 건 실제로는 20° 회전이다. 그냥 빼면 -340°가 돼
 * 반대쪽으로 한 바퀴 가까이 돈다. 차이를 -π–π로 접어서 가까운 쪽을 고른다.
 */
export function lerpAngle(a: number, b: number, t: number): number {
  const TAU = Math.PI * 2;
  const diff = b - a;
  const shortest = diff - TAU * Math.round(diff / TAU);
  return a + shortest * t;
}

/**
 * @description 내 위치를 서버에 보내는 시점을 정하는 역할
 *
 * 매 프레임(60–144번/초) 보내면 메시지가 너무 많다. SEND_INTERVAL_MS마다, 그것도 바뀌었을 때만 보낸다.
 * 가만히 서 있으면 아무것도 보내지 않는다 — 받는 쪽은 마지막 위치에 그대로 그린다.
 */
export class PoseSender {
  private lastSentAt = -Infinity;
  private last: Pose | null = null;

  constructor(private readonly send: (pose: Pose) => void) {}

  /**
   * @param feet 지금 내 발 위치
   * @param yaw 마우스를 돌린 만큼 계속 커지거나 작아지는 값이다. 0–2π로 감싸서 보낸다.
   */
  update(now: number, feet: Vec3, yaw: number, pitch: number) {
    if (now - this.lastSentAt < SEND_INTERVAL_MS) return;
    const pose: Pose = { position: feet, yaw: wrapAngle(yaw), pitch };
    if (this.last && samePose(this.last, pose)) return;
    this.send(pose);
    this.last = pose;
    this.lastSentAt = now;
  }
}

/**
 * yaw를 0–2π로 감싸는 함수. 감싸지 않으면 몇 바퀴 돈 뒤 값이 커져서 f32로 보낼 때 정밀도를 잃는다
 * (f32는 유효 숫자가 7자리쯤이라 값이 클수록 소수점 아래가 뭉개진다).
 */
function wrapAngle(a: number): number {
  const TAU = Math.PI * 2;
  return ((a % TAU) + TAU) % TAU;
}

function samePose(a: Pose, b: Pose): boolean {
  return (
    a.position[0] === b.position[0] &&
    a.position[1] === b.position[1] &&
    a.position[2] === b.position[2] &&
    a.yaw === b.yaw &&
    a.pitch === b.pitch
  );
}
