// @vitest-environment jsdom
//
// 이 파일만 jsdom에서 돈다. 나머지 테스트는 DOM이 필요 없어 node 그대로 둔다.
import { beforeEach, describe, expect, it } from 'vitest';
import indexHtml from '../index.html?raw';
import { showStartMenu } from './worldMenu';

/**
 * 실제 index.html(스타일 포함)을 문서에 넣는다.
 *
 * 화면이 보이는지는 HTML 속성이 아니라 CSS가 정한다 — hidden 속성이 붙어 있어도 CSS가 display를
 * 덮으면 보인다. 그래서 마크업만 흉내 낸 가짜 HTML이 아니라 진짜 index.html의 <style>로 계산해야
 * 그 실수를 잡을 수 있다. innerHTML로 넣은 <script>는 실행되지 않으므로 main.ts는 돌지 않는다.
 */
function loadIndexHtml() {
  document.documentElement.innerHTML = indexHtml.replace(/<!doctype html>/i, '');
}

/** CSS까지 반영해 화면에 보이는지. 조상 중 하나라도 display: none이면 보이지 않는다 */
function isDisplayed(el: Element): boolean {
  for (let node: Element | null = el; node; node = node.parentElement) {
    if (getComputedStyle(node).display === 'none') return false;
  }
  return true;
}

function byId(id: string): HTMLElement {
  const el = document.getElementById(id);
  if (!el) throw new Error(`index.html에 #${id}가 없다`);
  return el;
}

describe('index.html', () => {
  beforeEach(loadIndexHtml);

  // 개별 요소가 아니라 규칙 전체를 지킨다: 나중에 다른 요소에 display를 주고 hidden으로 숨겨도 걸린다.
  it('hidden 속성이 붙은 요소는 CSS가 display를 정해도 보이지 않는다', () => {
    const hidden = [...document.querySelectorAll('[hidden]')];
    expect(hidden.length).toBeGreaterThan(0);
    for (const el of hidden) {
      expect(getComputedStyle(el).display, `#${el.id}`).toBe('none');
    }
  });
});

describe('시작 화면 탭', () => {
  beforeEach(async () => {
    loadIndexHtml();
    history.replaceState(null, '', '/');
    // IndexedDB가 없는 경우로 연다 — 탭 동작은 저장소와 상관없다.
    await showStartMenu(null);
  });

  it('처음에는 싱글플레이 패널만 보인다', () => {
    expect(isDisplayed(byId('panel-single'))).toBe(true);
    expect(isDisplayed(byId('panel-multi'))).toBe(false);
  });

  it('멀티플레이 탭을 누르면 싱글플레이 패널(새 월드 만들기)이 보이지 않는다', () => {
    byId('tab-multi').click();

    expect(isDisplayed(byId('panel-multi'))).toBe(true);
    expect(isDisplayed(byId('server-join'))).toBe(true);
    expect(isDisplayed(byId('panel-single'))).toBe(false);
    // 실제로 사용자가 헷갈렸던 것: 멀티플레이 탭에서 로컬 월드를 만드는 폼이 보였다.
    expect(isDisplayed(byId('world-create'))).toBe(false);
  });

  it('싱글플레이 탭으로 돌아오면 멀티플레이 패널이 다시 숨는다', () => {
    byId('tab-multi').click();
    byId('tab-single').click();

    expect(isDisplayed(byId('panel-single'))).toBe(true);
    expect(isDisplayed(byId('panel-multi'))).toBe(false);
  });

  it('#multiplayer 주소로 열면 멀티플레이 탭부터 보인다', async () => {
    loadIndexHtml();
    history.replaceState(null, '', '/#multiplayer');
    await showStartMenu(null);

    expect(isDisplayed(byId('panel-multi'))).toBe(true);
    expect(isDisplayed(byId('panel-single'))).toBe(false);
  });
});
