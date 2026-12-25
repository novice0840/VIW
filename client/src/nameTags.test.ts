import { describe, expect, it } from 'vitest';
import { mat4 } from './math';
import { projectToScreen } from './nameTags';
import { Player } from './player';

describe('projectToScreen', () => {
  // 원점에서 -Z를 보는 카메라 (yaw 0, pitch 0)
  const player = new Player();
  player.position = [0, 0, 0];
  const viewProj = mat4.multiply(player.getProjectionMatrix(800 / 600), player.getViewMatrix());

  it('정면에 있는 점은 화면 한가운데에 온다', () => {
    const [x, y] = projectToScreen(viewProj, [0, 0, -10], 800, 600)!;
    expect(x).toBeCloseTo(400);
    expect(y).toBeCloseTo(300);
  });

  it('위에 있는 점은 화면에서 위쪽(작은 y)에, 오른쪽 점은 오른쪽(큰 x)에 온다', () => {
    expect(projectToScreen(viewProj, [0, 2, -10], 800, 600)![1]).toBeLessThan(300);
    expect(projectToScreen(viewProj, [2, 0, -10], 800, 600)![0]).toBeGreaterThan(400);
  });

  // w로 나누면 뒤에 있는 점이 상하좌우가 뒤집힌 채 화면 안에 들어와 보일 수 있다. 숨겨야 한다.
  it('카메라 뒤에 있는 점은 null이다', () => {
    expect(projectToScreen(viewProj, [0, 0, 10], 800, 600)).toBeNull();
  });
});
