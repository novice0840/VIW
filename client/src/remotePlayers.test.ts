import { describe, expect, it } from 'vitest';
import type { Pose } from './protocol';
import { INTERPOLATION_DELAY_MS, PoseSender, RemotePlayers, SEND_INTERVAL_MS, lerpAngle } from './remotePlayers';

function pose(x: number, yaw = 0): Pose {
  return { position: [x, 0, 0], yaw, pitch: 0 };
}

const D = INTERPOLATION_DELAY_MS;

describe('RemotePlayers 보간', () => {
  function withTwoSnapshots(): RemotePlayers {
    const players = new RemotePlayers();
    players.add({ id: 1, nickname: 'a', pose: pose(0) }, 1000);
    players.push(1, pose(10), 1050);
    return players;
  }

  it('INTERPOLATION_DELAY_MS 전 시각의 위치를 앞뒤 스냅샷 사이에서 보간한다', () => {
    const players = withTwoSnapshots();
    // 그릴 시각 = 1025 → 1000과 1050의 한가운데
    expect(players.sample(1025 + D)[0].pose.position[0]).toBeCloseTo(5);
  });

  it('첫 스냅샷보다 이른 시각이면 첫 위치, 마지막보다 늦으면 마지막 위치에 멈춘다', () => {
    const players = withTwoSnapshots();
    expect(players.sample(900 + D)[0].pose.position[0]).toBe(0);
    // 마지막 이후를 예측해서 앞으로 더 가지 않는다
    expect(players.sample(5000 + D)[0].pose.position[0]).toBe(10);
  });

  it('오래 멈췄다가 움직이면 순간 이동하지 않고 한 전송 주기에 걸쳐 움직인다', () => {
    const players = new RemotePlayers();
    players.add({ id: 1, nickname: 'a', pose: pose(0) }, 0);
    // 5초 동안 소식이 없다가 새 위치가 온다
    players.push(1, pose(10), 5000);

    // 새 위치를 받은 직후의 그릴 시각은 4900이다. 끼워 넣은 스냅샷(4950에 0) 이전이라 아직 출발 전이다.
    expect(players.sample(5000)[0].pose.position[0]).toBe(0);
    // 4950–5000 구간의 한가운데
    expect(players.sample(4975 + D)[0].pose.position[0]).toBeCloseTo(5);
  });

  it('나간 플레이어는 더 그리지 않는다', () => {
    const players = withTwoSnapshots();
    players.remove(1);
    expect(players.sample(2000)).toEqual([]);
  });

  it('모르는 플레이어의 위치는 무시한다', () => {
    const players = new RemotePlayers();
    players.push(99, pose(1), 0);
    expect(players.sample(1000)).toEqual([]);
  });
});

describe('lerpAngle', () => {
  it('짧은 쪽으로 돈다 — 350°에서 10°로 가는 중간은 0°다', () => {
    const deg = Math.PI / 180;
    const mid = lerpAngle(350 * deg, 10 * deg, 0.5);
    // 0° 또는 360°(같은 방향)
    expect(Math.cos(mid)).toBeCloseTo(1);
    expect(Math.sin(mid)).toBeCloseTo(0);
  });
});

describe('PoseSender', () => {
  it('전송 주기보다 자주 보내지 않고, 바뀌지 않았으면 보내지 않는다', () => {
    const sent: Pose[] = [];
    const sender = new PoseSender((p) => sent.push(p));

    sender.update(0, [1, 2, 3], 0, 0);
    sender.update(SEND_INTERVAL_MS / 2, [5, 2, 3], 0, 0); // 너무 이르다
    sender.update(SEND_INTERVAL_MS, [5, 2, 3], 0, 0);
    sender.update(SEND_INTERVAL_MS * 2, [5, 2, 3], 0, 0); // 그대로다

    expect(sent.map((p) => p.position[0])).toEqual([1, 5]);
  });

  it('yaw는 0–2π로 감싸서 보낸다', () => {
    const sent: Pose[] = [];
    const sender = new PoseSender((p) => sent.push(p));
    sender.update(0, [0, 0, 0], -Math.PI / 2 - Math.PI * 20, 0);
    expect(sent[0].yaw).toBeCloseTo(Math.PI * 1.5);
  });
});
