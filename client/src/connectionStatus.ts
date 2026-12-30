import { menuUrl } from './worldMenu';

/**
 * @description 연결 상태 화면에 보여 줄 상태
 *
 * - connecting: 서버에 접속하고 Welcome을 기다리는 중
 * - failed: 월드에 들어가기 전에 실패했다 (서버가 꺼져 있음, 닉네임 중복 등)
 * - disconnected: 플레이하다가 연결이 끊겼다
 */
export type ConnectionState =
  | { kind: 'connecting'; worldId: string }
  | { kind: 'failed'; reason: string }
  | { kind: 'disconnected'; reason: string };

/**
 * @description WebSocket이 닫힌 이유를 사람이 읽을 문장으로 바꾸는 함수
 *
 * 서버가 이유를 적어 닫으면(닉네임 중복 등) 그 문장이 그대로 온다. 이유 없이 끊기면 코드만 온다.
 * 1006은 브라우저가 붙이는 코드로, 닫는 절차 없이 연결이 사라졌다는 뜻이다 — 서버가 꺼졌거나 네트워크가 끊겼다.
 */
export function describeCloseReason(reason: string): string {
  if (reason === '코드 1006') return '서버가 꺼졌거나 네트워크가 끊겼어요.';
  return reason;
}

/**
 * @description 연결 상태 화면을 보여 주는 함수. 같은 화면을 상태만 바꿔 다시 쓴다
 *
 * 어느 상태든 시작 화면의 멀티플레이 탭으로 돌아가는 버튼이 있다. 접속 중에는 "취소" 역할이다.
 * 돌아갈 때 페이지를 새로 불러오므로 열려 있던 연결과 게임 상태가 함께 정리된다.
 */
export function showConnectionStatus(state: ConnectionState) {
  const overlay = document.getElementById('connection')!;
  const title = document.getElementById('connection-title')!;
  const detail = document.getElementById('connection-detail')!;
  const back = document.getElementById('connection-back') as HTMLButtonElement;

  switch (state.kind) {
    case 'connecting':
      title.textContent = '접속 중…';
      detail.textContent = `서버 월드 '${state.worldId}'에 들어가는 중이에요.`;
      back.textContent = '취소';
      break;
    case 'failed':
      title.textContent = '접속하지 못했어요';
      detail.textContent = describeCloseReason(state.reason);
      back.textContent = '시작 화면으로';
      break;
    case 'disconnected':
      title.textContent = '서버와 연결이 끊겼어요';
      detail.textContent = describeCloseReason(state.reason);
      back.textContent = '시작 화면으로';
      // 마우스가 게임에 잠겨 있으면 버튼을 누를 수 없다.
      document.exitPointerLock();
      break;
  }
  back.onclick = () => location.assign(menuUrl('multiplayer'));
  overlay.style.display = 'flex';
}

export function hideConnectionStatus() {
  document.getElementById('connection')!.style.display = 'none';
}
