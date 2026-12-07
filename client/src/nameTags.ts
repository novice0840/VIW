import { mat4, type Mat4, type Vec3 } from './math';
import { NAME_TAG_HEIGHT } from './playerModel';
import type { RemotePlayerView } from './remotePlayers';

// 이보다 멀리 있는 플레이어의 닉네임은 숨긴다. 안개 너머의 라벨만 둥둥 떠 보이지 않게.
const MAX_TAG_DISTANCE = 48;

/**
 * @description 월드 좌표를 화면의 CSS 픽셀 좌표로 바꾸는 함수
 * @returns 카메라 뒤에 있으면 null
 *
 * 셰이더가 정점마다 하는 일을 CPU에서 한 점에 대해 그대로 한다.
 * 1. viewProj를 곱해 클립 좌표 (x, y, z, w)를 얻는다.
 * 2. w로 나눠 NDC(-1–1)로 만든다 (원근 나눗셈). w <= 0이면 카메라 뒤라 나누면 상하좌우가 뒤집힌다.
 * 3. NDC를 화면 크기에 맞춘다. NDC는 y가 위로 갈수록 크고, 화면(CSS)은 아래로 갈수록 커서 y를 뒤집는다.
 */
export function projectToScreen(viewProj: Mat4, point: Vec3, width: number, height: number): [number, number] | null {
  const [x, y, , w] = mat4.transform(viewProj, [point[0], point[1], point[2], 1]);
  if (w <= 0) return null;
  const ndcX = x / w;
  const ndcY = y / w;
  return [(ndcX * 0.5 + 0.5) * width, (1 - (ndcY * 0.5 + 0.5)) * height];
}

/**
 * @description 다른 플레이어 머리 위에 닉네임을 띄우는 HTML 라벨들
 *
 * 글자는 WebGPU로 그리려면 글꼴 텍스처부터 만들어야 해서, 화면 위에 겹친 HTML 요소로 그린다.
 * 대신 깊이 버퍼를 모르므로 벽 뒤에 있는 플레이어의 닉네임도 보인다 (마크도 그렇다).
 */
export class NameTags {
  private readonly tags = new Map<number, HTMLDivElement>();

  constructor(private readonly container: HTMLElement) {}

  /**
   * @param width, height 캔버스의 CSS 크기. 캔버스 버퍼 크기(devicePixelRatio를 곱한 값)가 아니다 —
   *                      라벨은 CSS 좌표로 놓이기 때문이다.
   */
  update(players: RemotePlayerView[], viewProj: Mat4, cameraPos: Vec3, width: number, height: number) {
    const seen = new Set<number>();
    for (const { id, nickname, pose } of players) {
      seen.add(id);
      const tag = this.tagFor(id, nickname);
      const [x, y, z] = pose.position;
      const anchor: Vec3 = [x, y + NAME_TAG_HEIGHT, z];
      const far = Math.hypot(x - cameraPos[0], y - cameraPos[1], z - cameraPos[2]) > MAX_TAG_DISTANCE;
      const screen = far ? null : projectToScreen(viewProj, anchor, width, height);
      if (!screen) {
        tag.style.display = 'none';
        continue;
      }
      tag.style.display = '';
      // left/top 대신 transform을 쓴다. transform은 레이아웃을 다시 계산하지 않아 매 프레임 바꿔도 싸다.
      tag.style.transform = `translate(${screen[0]}px, ${screen[1]}px) translate(-50%, -100%)`;
    }

    // 나간 플레이어의 라벨을 지운다.
    for (const [id, tag] of this.tags) {
      if (!seen.has(id)) {
        tag.remove();
        this.tags.delete(id);
      }
    }
  }

  private tagFor(id: number, nickname: string): HTMLDivElement {
    let tag = this.tags.get(id);
    if (!tag) {
      tag = document.createElement('div');
      tag.className = 'nametag';
      // 닉네임은 다른 사람이 입력한 문자열이라 innerHTML이 아니라 textContent로 넣는다.
      tag.textContent = nickname;
      this.container.appendChild(tag);
      this.tags.set(id, tag);
    }
    return tag;
  }
}
