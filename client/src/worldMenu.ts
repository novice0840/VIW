import { DEFAULT_WORLD_NAME, createLocalWorld, isPlayable } from './localWorld';
import {
  loadServerJoinInfo,
  saveServerJoinInfo,
  serverWorldUrl,
  validateServerJoinInfo,
} from './serverJoin';
import type { WorldRecord, WorldStore } from './worldStore';

/** 시작 화면의 탭 */
export type MenuTab = 'single' | 'multiplayer';

// IndexedDB를 쓸 수 없는 브라우저에서 여는 임시 월드의 id. 저장되지 않으므로 아무 값이어도 된다.
const TEMPORARY_WORLD_ID = 'temporary';

/**
 * 화면 전환은 주소로 한다. `?world=<id>`가 있으면 그 월드를 플레이하고, 없으면 시작 화면이다.
 *
 * 월드를 고르거나 나갈 때 페이지를 새로 불러온다. 렌더러(GPU 자원), 이벤트 리스너, 프레임 루프를
 * 하나하나 정리하는 코드 없이도 이전 월드의 상태가 남지 않는다. 브라우저 뒤로 가기도 그대로 동작한다.
 */
export function worldUrl(id: string): string {
  return `${location.pathname}?world=${encodeURIComponent(id)}`;
}

/**
 * @description 시작 화면 주소. 탭은 주소의 #으로 고른다
 *
 * 서버 월드에서 나오면 멀티플레이 탭으로 돌아가야 다시 접속하기 편하다. #은 서버로 가지 않고
 * ?world= 같은 검색 부분과도 섞이지 않아, 화면을 고르는 규칙(main)을 건드리지 않는다.
 */
export function menuUrl(tab: MenuTab = 'single'): string {
  return tab === 'multiplayer' ? `${location.pathname}#multiplayer` : location.pathname;
}

/**
 * @description 시작 화면 — 싱글플레이(로컬 월드 목록)와 멀티플레이(서버 접속) 탭
 * @param store 로컬 월드 저장소. IndexedDB를 쓸 수 없으면 null — 싱글플레이는 임시 월드만 열 수 있다
 */
export async function showStartMenu(store: WorldStore | null) {
  document.getElementById('world-menu')!.style.display = 'flex';
  setupTabs(location.hash === '#multiplayer' ? 'multiplayer' : 'single');
  setupServerJoin();
  await setupSingleplayer(store);
}

function setupTabs(initial: MenuTab) {
  const tabs: Record<MenuTab, [HTMLButtonElement, HTMLElement]> = {
    single: [document.getElementById('tab-single') as HTMLButtonElement, document.getElementById('panel-single')!],
    multiplayer: [document.getElementById('tab-multi') as HTMLButtonElement, document.getElementById('panel-multi')!],
  };
  const select = (tab: MenuTab) => {
    for (const [name, [button, panel]] of Object.entries(tabs)) {
      const selected = name === tab;
      button.setAttribute('aria-selected', String(selected));
      panel.hidden = !selected;
    }
    // 탭을 주소에 남긴다. 새로 고침해도 같은 탭이다. replaceState라 뒤로 가기 기록은 쌓이지 않는다.
    history.replaceState(null, '', menuUrl(tab));
  };
  for (const [name, [button]] of Object.entries(tabs)) {
    button.addEventListener('click', () => select(name as MenuTab));
  }
  select(initial);
}

/**
 * @description 멀티플레이 탭 — 서버 주소, 닉네임, 월드 id를 받아 서버 월드 주소로 이동한다
 *
 * 입력칸은 지난번에 쓴 값으로 채운다. 접속을 누르는 순간 저장해서, 접속에 실패해 돌아와도 다시 쓸 수 있다.
 */
function setupServerJoin() {
  const form = document.getElementById('server-join') as HTMLFormElement;
  const server = document.getElementById('join-server') as HTMLInputElement;
  const nickname = document.getElementById('join-nickname') as HTMLInputElement;
  const worldId = document.getElementById('join-world') as HTMLInputElement;

  const storage = localStorageOrNull();
  const saved = loadServerJoinInfo(storage);
  server.value = saved.server;
  nickname.value = saved.nickname;
  worldId.value = saved.worldId;

  form.addEventListener('submit', (e) => {
    e.preventDefault();
    const info = validateServerJoinInfo({ server: server.value, nickname: nickname.value, worldId: worldId.value });
    if (typeof info === 'string') {
      alert(info);
      return;
    }
    saveServerJoinInfo(storage, info);
    location.assign(serverWorldUrl(info));
  });
}

/**
 * @description localStorage. 쓸 수 없으면 null
 *
 * 사생활 보호 설정에 따라 localStorage에 접근하는 것만으로 예외를 던지는 브라우저가 있다.
 */
function localStorageOrNull(): Storage | null {
  try {
    return window.localStorage;
  } catch {
    return null;
  }
}

/**
 * @description 싱글플레이 탭. IndexedDB를 쓸 수 없으면 임시 월드 버튼만 보여 준다
 */
async function setupSingleplayer(store: WorldStore | null) {
  if (!store) {
    document.getElementById('single-unavailable')!.hidden = false;
    document.getElementById('single-worlds')!.hidden = true;
    document
      .getElementById('play-temporary')!
      .addEventListener('click', () => location.assign(worldUrl(TEMPORARY_WORLD_ID)));
    return;
  }
  await setupWorldList(store);
}

/**
 * @description 로컬 월드 목록과 새 월드 만들기
 */
async function setupWorldList(store: WorldStore) {
  const list = document.getElementById('world-list')!;
  const form = document.getElementById('world-create') as HTMLFormElement;
  const nameInput = document.getElementById('world-name') as HTMLInputElement;
  const seedInput = document.getElementById('world-seed') as HTMLInputElement;

  nameInput.placeholder = DEFAULT_WORLD_NAME;

  const render = async () => {
    const worlds = await store.listWorlds();
    list.replaceChildren(...worlds.map((w) => worldRow(w, render)));
    if (worlds.length === 0) {
      const empty = document.createElement('li');
      empty.className = 'world-empty';
      empty.textContent = '아직 만든 월드가 없어요.';
      list.appendChild(empty);
    }
  };

  /**
   * @description 월드 한 줄 — 이름, 마지막 플레이 시각, 시드, 플레이·삭제 버튼
   */
  function worldRow(world: WorldRecord, refresh: () => Promise<void>): HTMLLIElement {
    const row = document.createElement('li');
    row.className = 'world-row';

    // 이름은 사용자가 입력한 문자열이라 innerHTML이 아니라 textContent로 넣는다.
    const info = document.createElement('div');
    info.className = 'world-info';
    const name = document.createElement('div');
    name.className = 'world-title';
    name.textContent = world.name;
    const detail = document.createElement('div');
    detail.className = 'world-detail';
    const playable = isPlayable(world);
    detail.textContent = playable
      ? `${new Date(world.lastPlayedAt).toLocaleString()} · 시드 ${world.seed}`
      : '이전 버전에서 만든 월드라 열 수 없어요';
    info.append(name, detail);

    const play = document.createElement('button');
    play.textContent = '플레이';
    play.disabled = !playable;
    play.addEventListener('click', () => location.assign(worldUrl(world.id)));

    const remove = document.createElement('button');
    remove.textContent = '삭제';
    remove.className = 'danger';
    remove.addEventListener('click', async () => {
      if (!confirm(`'${world.name}' 월드를 삭제할까요? 되돌릴 수 없어요.`)) return;
      await store.deleteWorld(world.id);
      await refresh();
    });

    row.append(info, play, remove);
    return row;
  }

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const record = await createLocalWorld(store, nameInput.value, seedInput.value);
    location.assign(worldUrl(record.id));
  });

  await render();
}
