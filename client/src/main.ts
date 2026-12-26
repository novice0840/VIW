import { Renderer } from './renderer';
import { Player, type PlayerState } from './player';
import { BlockType, isSolid } from './block';
import { raycast, type RaycastHit } from './raycast';
import { WORLD_HEIGHT } from './chunk';
import { Hotbar } from './hotbar';
import { DebugHud } from './debugHud';
import { stats } from './stats';
import { openLocalWorld, openStore, openTemporaryWorld, type OpenedWorld } from './localWorld';
import { openRemoteWorld, randomNickname, serverUrl } from './remoteWorld';
import { encodeMove, encodeSetBlock, type Pose } from './protocol';
import { PoseSender, type RemotePlayers } from './remotePlayers';
import { playerBoxes } from './playerModel';
import { NameTags } from './nameTags';
import type { World } from './world';
import { WorldSaver } from './worldSaver';
import { menuUrl, showStartMenu } from './worldMenu';
import { hideConnectionStatus, showConnectionStatus } from './connectionStatus';

// 블록을 바꾸지 않아도 플레이어 위치가 저장되도록 이 간격마다 저장한다.
const AUTOSAVE_INTERVAL_MS = 30_000;

// 블록을 조준할 수 있는 최대 거리 (마인크래프트의 손 닿는 거리 ≈ 4.5~5블록)
const REACH = 6;

// MouseEvent.button 값 (Pointer Events 스펙의 Left/Middle/Right Mouse 명명을 따름).
// 주의: 물리적 위치가 아니라 OS가 정한 순서라, 왼손잡이 설정을 켜면
// 물리적 오른쪽 버튼이 Left(0)를 보낸다.
const enum MouseButton {
  Left = 0,
  Middle = 1, // 휠 클릭
  Right = 2,
}

/**
 * @description 로컬 월드와 서버 월드가 게임 루프에 넘기는 것 — 게임 루프는 이것만 보고 둘을 구분하지 않는다
 */
interface GameSetup {
  world: World;
  /** 일시정지 메뉴 제목 */
  title: string;
  seed: number;
  /** 저장해 둔 플레이어 상태. 있으면 그대로 복원한다 */
  savedPlayer: PlayerState | null;
  /** 처음 설 발 위치와 시선. savedPlayer와 startPose가 모두 없으면 스폰 기둥 맨 위를 찾아 세운다 */
  startPose: Pose | null;
  /** 로컬 월드의 저장 담당을 만드는 함수. 저장하지 않는 월드면 null */
  createSaver: ((getPlayerState: () => PlayerState) => WorldSaver) | null;
  exitLabel: string;
  /** 나가면 돌아갈 시작 화면 주소 */
  exitUrl: string;
  /**
   * 플레이어가 블록을 바꾸려 할 때 부른다.
   * 로컬 월드는 바로 바꾸고, 서버 월드는 서버에 요청만 한다 (반영은 서버 응답이 올 때).
   */
  requestSetBlock: (x: number, y: number, z: number, type: BlockType) => void;
  /** 같은 월드의 다른 플레이어들. 혼자 하는 로컬 월드면 null */
  others: RemotePlayers | null;
  /** 내 위치를 다른 플레이어들에게 알리는 함수. 로컬 월드면 null */
  sendPose: ((pose: Pose) => void) | null;
}

/**
 * @description 시작 지점 — 주소에 따라 시작 화면을 보여 주거나 월드를 연다
 *
 * - `?server=<주소>&world=<id>`: 서버 월드에 접속 (`&name=<닉네임>`은 선택). 시작 화면의 멀티플레이 탭이 이 주소로 보낸다
 * - `?world=<id>`: 그 로컬 월드를 플레이. IndexedDB를 쓸 수 없으면 저장되지 않는 임시 월드를 연다
 * - 둘 다 없음: 시작 화면 (`#multiplayer`면 멀티플레이 탭)
 */
async function main() {
  const canvas = document.getElementById('canvas') as HTMLCanvasElement;

  if (!navigator.gpu) {
    document.getElementById('no-webgpu')!.style.display = 'block';
    return;
  }

  const params = new URLSearchParams(location.search);
  const server = params.get('server');
  const worldId = params.get('world');

  if (server !== null) {
    if (!worldId) {
      showConnectionStatus({ kind: 'failed', reason: '주소에 월드 id(&world=…)가 없어요.' });
      return;
    }
    showConnectionStatus({ kind: 'connecting', worldId });
    let setup: GameSetup;
    try {
      setup = await remoteSetup(server, worldId, params.get('name')?.trim() || randomNickname());
    } catch (err) {
      console.error(err);
      showConnectionStatus({ kind: 'failed', reason: err instanceof Error ? err.message : String(err) });
      return;
    }
    hideConnectionStatus();
    await startGame(canvas, setup);
    return;
  }

  const store = await openStore();

  if (worldId === null) {
    await showStartMenu(store);
    return;
  }

  const opened = store ? await openLocalWorld(store, worldId) : await openTemporaryWorld();
  if (!opened) {
    // 삭제됐거나 이전 버전이라 열 수 없는 월드. 시작 화면으로 돌아간다.
    console.warn(`월드 ${worldId}를 열 수 없어 시작 화면으로 돌아간다`);
    location.replace(menuUrl());
    return;
  }

  await startGame(canvas, localSetup(opened));
}

function localSetup({ world, record, store }: OpenedWorld): GameSetup {
  return {
    world,
    title: record.name,
    seed: record.seed,
    savedPlayer: record.player,
    startPose: null,
    createSaver: store ? (getPlayerState) => new WorldSaver(store, world, record, getPlayerState) : null,
    exitLabel: store ? '저장 후 나가기' : '나가기 (저장되지 않음)',
    exitUrl: menuUrl(),
    requestSetBlock: (x, y, z, type) => world.setBlock(x, y, z, type),
    others: null,
    sendPose: null,
  };
}

/**
 * @description 서버 월드에 접속해 게임 설정을 만드는 함수
 *
 * 저장은 서버의 일이라 createSaver가 없다. 서버가 바뀐 블록과 플레이어 위치를 DB에 저장하고,
 * 같은 닉네임으로 다시 들어오면 Welcome에 마지막 자리를 담아 보낸다.
 */
async function remoteSetup(server: string, worldId: string, nickname: string): Promise<GameSetup> {
  const remote = await openRemoteWorld(serverUrl(server), worldId, nickname);
  const { world, welcome, connection, players } = remote;
  remote.onDisconnect = (reason) => showConnectionStatus({ kind: 'disconnected', reason });
  return {
    world,
    title: `서버 월드 ${worldId}`,
    seed: welcome.seed,
    savedPlayer: null,
    startPose: welcome.pose,
    createSaver: null,
    exitLabel: '나가기',
    exitUrl: menuUrl('multiplayer'),
    requestSetBlock: (x, y, z, type) => connection.send(encodeSetBlock(x, y, z, type)),
    others: players,
    sendPose: (pose) => connection.send(encodeMove(pose)),
  };
}

/**
 * @description 연 월드로 게임을 시작하는 함수
 */
async function startGame(canvas: HTMLCanvasElement, setup: GameSetup) {
  const { world } = setup;
  // WebGPU API를 직접 다루며 화면에 세계를 그리는 역할
  const renderer = new Renderer();
  // 플레이어의 물리·입력과 1인칭 시점을 함께 담당
  const player = new Player();

  try {
    await renderer.init(canvas, world);
  } catch (e) {
    document.getElementById('no-webgpu')!.style.display = 'block';
    console.error(e);
    return;
  }

  player.world = world;
  if (setup.savedPlayer) {
    player.applyState(setup.savedPlayer);
  } else if (setup.startPose) {
    player.placeFeetAt(setup.startPose.position);
    player.yaw = setup.startPose.yaw;
    player.pitch = setup.startPose.pitch;
  }
  // 청크는 비동기로 도착한다. 발밑 지형이 없으면 시작하자마자 떨어지므로 주변 청크를 기다린다.
  await world.loadAround(player.position[0], player.position[2], 1);
  if (!setup.savedPlayer && !setup.startPose) {
    // 처음 여는 로컬 월드라 저장된 위치가 없다. 스폰 기둥의 가장 높은 블록 위에 세운다.
    const spawnX = Math.floor(player.position[0]);
    const spawnZ = Math.floor(player.position[2]);
    let spawnY = WORLD_HEIGHT - 1;
    while (spawnY > 0 && !isSolid(world.getBlock(spawnX, spawnY, spawnZ))) {
      spawnY--;
    }
    player.placeFeetAt([player.position[0], spawnY + 1, player.position[2]]);
  }

  const saver = setup.createSaver?.(() => player.getState()) ?? null;
  if (saver) {
    setInterval(() => void saver.flush(), AUTOSAVE_INTERVAL_MS);
    // 탭을 숨기거나 닫을 때 저장한다. visibilitychange(hidden)는 탭 전환, 창 최소화, 닫기에서
    // 대부분 불리고 pagehide보다 먼저 와서 비동기 저장이 끝날 시간이 더 있다. pagehide는 그걸 놓친 경우의 보험이다.
    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'hidden') void saver.flush();
    });
    window.addEventListener('pagehide', () => void saver.flush());
  }

  player.attachEvents(canvas);
  setupPauseMenu(canvas, setup.title, setup.exitLabel, setup.exitUrl, saver);

  const hotbar = new Hotbar(
    document.getElementById('hotbar')!,
    document.getElementById('block-name')!,
  );

  // 매 프레임 갱신되는 조준 대상. 하이라이트 렌더링과 클릭 처리가 같은 값을 본다.
  let aimed: RaycastHit | null = null;

  canvas.addEventListener('mousedown', (e) => {
    if (document.pointerLockElement !== canvas) return;

    const hit = aimed;
    if (!hit) return;

    if (e.button === MouseButton.Left) {
      // 좌클릭 = 파괴. y=0은 월드 바닥(베드락 역할)이라 뚫리지 않게 보호 (서버 월드는 서버도 한 번 더 검사한다)
      if (hit.block[1] === 0) return;
      // 메시 갱신과 저장은 World의 블록 변경 구독자가 맡는다.
      setup.requestSetBlock(hit.block[0], hit.block[1], hit.block[2], BlockType.Air);
    } else if (e.button === MouseButton.Right) {
      // 우클릭 = 설치. 맞은 면의 법선 방향 한 칸 앞이 설치 위치
      const px = hit.block[0] + hit.normal[0];
      const py = hit.block[1] + hit.normal[1];
      const pz = hit.block[2] + hit.normal[2];
      if (py < 0 || py >= WORLD_HEIGHT) return;
      if (player.occupiesBlock(px, py, pz)) return;
      setup.requestSetBlock(px, py, pz, player.selectedBlock);
    }
  });

  // 우클릭 시 브라우저 컨텍스트 메뉴가 뜨지 않도록 차단
  canvas.addEventListener('contextmenu', (e) => e.preventDefault());

  const debugHud = new DebugHud(document.getElementById('debug')!);
  const nameTags = new NameTags(document.getElementById('nametags')!);
  const poseSender = setup.sendPose ? new PoseSender(setup.sendPose) : null;

  // 디버그 키는 포인터 잠금 여부와 상관없이 받는다 — 숫자를 보면서 마우스를 풀어 둘 때가 많다.
  document.addEventListener('keydown', (e) => {
    if (e.repeat) return;
    if (e.code === 'F3') {
      // F3은 브라우저의 '다음 찾기' 단축키라 기본 동작을 막아야 한다.
      e.preventDefault();
      debugHud.toggle();
    } else if (e.code === 'BracketLeft') {
      renderer.changeRenderDistance(-1);
    } else if (e.code === 'BracketRight') {
      renderer.changeRenderDistance(1);
    }
  });

  const dpr = window.devicePixelRatio || 1;
  const resize = () => {
    const w = Math.max(1, Math.floor(canvas.clientWidth * dpr));
    const h = Math.max(1, Math.floor(canvas.clientHeight * dpr));
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w;
      canvas.height = h;
      renderer.onResize(w, h);
    }
  };
  const ro = new ResizeObserver(resize);
  ro.observe(canvas);
  resize();

  let lastTime = performance.now();

  function frame(timestamp: number) {
    const cpuStart = performance.now();
    const frameMs = timestamp - lastTime;
    const dt = Math.min(frameMs / 1000, 0.1);
    lastTime = timestamp;

    player.update(dt);
    hotbar.update(player.selectedBlock);
    poseSender?.update(performance.now(), player.getFeetPosition(), player.yaw, player.pitch);
    // 조준 대상은 플레이어가 움직인 뒤에 구해야 이번 프레임 화면과 어긋나지 않는다.
    aimed = raycast(world, player.position, player.getForward(), REACH);
    // 다른 플레이어의 위치는 받은 시각 기준이라, 같은 시계(performance.now)로 그릴 시각을 정한다.
    const others = setup.others?.sample(performance.now()) ?? [];
    renderer.render(
      player,
      timestamp / 1000,
      aimed && aimed.block,
      others.flatMap((o) => playerBoxes(o.id, o.pose, o.walk)),
    );
    nameTags.update(others, renderer.viewProjection, player.position, canvas.clientWidth, canvas.clientHeight);

    // CPU 시간 = 이번 프레임에 JS가 일한 시간. GPU는 submit 이후 따로 일하므로 여기에 들어가지 않는다.
    stats.endFrame(frameMs, performance.now() - cpuStart);
    const report = stats.takeReport(performance.now());
    if (report) {
      debugHud.update(report, {
        position: player.position,
        renderDistance: renderer.renderDistance,
        seed: setup.seed,
        gpuTimingSupported: renderer.gpuTimingSupported,
      });
    }

    requestAnimationFrame(frame);
  }

  requestAnimationFrame(frame);
}

/**
 * @description 마우스 잠금이 풀려 있는 동안 일시정지 메뉴를 보여 주는 함수
 * @param saver null이면 저장하지 않고 나간다 (임시 월드, 서버 월드)
 *
 * 게임을 처음 열었을 때도 잠금 전이라 이 메뉴가 보인다 — "게임으로 돌아가기"가 시작 버튼 역할을 한다.
 * 화면은 메뉴 뒤에서 계속 그려진다 (마크처럼 시간을 멈추지는 않는다).
 */
function setupPauseMenu(
  canvas: HTMLCanvasElement,
  title: string,
  exitLabel: string,
  exitUrl: string,
  saver: WorldSaver | null,
) {
  const menu = document.getElementById('pause-menu')!;
  const resume = document.getElementById('resume') as HTMLButtonElement;
  const exit = document.getElementById('exit-world') as HTMLButtonElement;
  document.getElementById('pause-title')!.textContent = title;
  exit.textContent = exitLabel;

  const update = () => {
    menu.style.display = document.pointerLockElement === canvas ? 'none' : 'flex';
  };
  document.addEventListener('pointerlockchange', update);
  update();

  resume.addEventListener('click', () => {
    // ESC로 잠금을 푼 직후 1초 정도는 브라우저가 다시 잠그는 요청을 거절한다 (Chrome).
    // 거절돼도 메뉴가 그대로 남아 다시 누르면 되므로 에러는 무시한다.
    void Promise.resolve(canvas.requestPointerLock()).catch(() => {});
  });

  exit.addEventListener('click', async () => {
    exit.disabled = true;
    resume.disabled = true;
    exit.textContent = '저장 중…';
    if (saver && !(await saver.flush())) {
      alert('저장하지 못했어요. 잠시 뒤 다시 시도해 주세요.');
      exit.disabled = false;
      resume.disabled = false;
      exit.textContent = '저장 후 나가기';
      return;
    }
    location.assign(exitUrl);
  });
}

main();
