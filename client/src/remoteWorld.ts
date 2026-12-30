import { RemoteChunkSource } from './chunkSource';
import { ServerConnection } from './connection';
import {
  ServerMessageType,
  encodeChunkRequest,
  encodeJoin,
  type ServerMessage,
  type Welcome,
} from './protocol';
import { RemotePlayers } from './remotePlayers';
import { World } from './world';

// 서버의 MAX_NICKNAME_LENGTH와 같다. 넘으면 서버가 연결을 끊는다.
export const MAX_NICKNAME_LENGTH = 16;

export interface RemoteWorld {
  world: World;
  welcome: Welcome;
  connection: ServerConnection;
  /** 같은 월드의 다른 플레이어들. 나는 들어 있지 않다. */
  players: RemotePlayers;
  /** 월드에 들어간 뒤 연결이 끊기면 한 번 불린다. 화면에 알리는 쪽(main)이 정한다. */
  onDisconnect: (reason: string) => void;
}

/**
 * @description 주소의 server 값을 WebSocket 주소로 바꾸는 함수
 *
 * - 비어 있으면(`?server=`) 빌드할 때 정한 기본 서버(VITE_GAME_SERVER). 정하지 않았으면 이 페이지와 같은 호스트다.
 *   배포에서는 페이지(Vercel)와 게임 서버(Railway)의 호스트가 다르고, 개발 중에는 Vite가 /ws를 게임 서버로 넘겨 준다.
 * - `호스트:포트`면 그 호스트의 /ws
 * - `ws://…`나 `wss://…`처럼 스킴까지 있으면 그대로
 *
 * https 페이지에서는 ws://에 접속할 수 없어(혼합 콘텐츠 차단) 스킴을 페이지에 맞춘다.
 */
export function serverUrl(server: string): string {
  const target = server || import.meta.env.VITE_GAME_SERVER || location.host;
  if (target.includes('://')) return target;
  const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
  return `${scheme}://${target}/ws`;
}

export function randomNickname(): string {
  return `player${Math.floor(Math.random() * 10000)}`;
}

/**
 * @description 서버 월드에 접속하는 함수. 서버가 Welcome을 보내면 resolve된다
 * @throws 접속하지 못했거나 Welcome 전에 연결이 끊기면. 메시지는 연결이 닫힌 이유다 (서버가 적은 문장이나 `코드 N`)
 *
 * 서버 월드에서는 서버가 기준이다.
 * - 청크: RemoteChunkSource가 서버에 요청하고 ChunkData로 받는다.
 * - 블록: 플레이어의 변경은 SetBlock으로 요청만 한다. 서버가 반영한 결과(BlockUpdate)가 오면 그때
 *   World에 넣는다 — 본인이 바꾼 블록도 이 경로로 들어온다. 그래서 World에 들어오는 블록 변경은
 *   전부 서버가 확정한 것이고, 서버로 다시 보낼 일이 없다.
 * - 다른 플레이어: Welcome의 접속자 목록으로 시작해, PlayerJoin/Leave/State로 갱신한다.
 */
export async function openRemoteWorld(url: string, worldId: string, nickname: string): Promise<RemoteWorld> {
  const connection = await ServerConnection.open(url);
  const source = new RemoteChunkSource((cx, cz) => connection.send(encodeChunkRequest(cx, cz)));
  const world = new World(source);
  const players = new RemotePlayers();
  // Welcome을 받은 뒤에 채운다. 끊겼을 때 이게 있으면 플레이 중에 끊긴 것이고, 없으면 들어가지 못한 것이다.
  let joined: RemoteWorld | null = null;

  const welcome = await new Promise<Welcome>((resolve, reject) => {
    connection.onMessage = (message: ServerMessage) => {
      switch (message.type) {
        case ServerMessageType.Welcome:
          for (const other of message.others) players.add(other, performance.now());
          resolve(message);
          break;
        case ServerMessageType.ChunkData:
          source.receive(message.cx, message.cz, message.bytes);
          break;
        case ServerMessageType.BlockUpdate:
          // 서버는 이 청크를 받아 간 클라이언트에게만 알린다. 메시지는 보낸 순서대로 오므로 청크가 이미 있다.
          world.setBlock(message.x, message.y, message.z, message.block);
          break;
        case ServerMessageType.PlayerJoin:
          players.add(message.player, performance.now());
          break;
        case ServerMessageType.PlayerLeave:
          players.remove(message.id);
          break;
        case ServerMessageType.PlayerState:
          players.push(message.id, message.pose, performance.now());
          break;
      }
    };
    connection.onClose = (reason) => {
      console.warn(`서버와 연결이 끊겼다: ${reason}`);
      // 기다리던 청크는 다시 오지 않는다. 실패로 끝내 World가 기다리지 않게 한다.
      source.failAll(new Error(`서버와 연결이 끊겼다: ${reason}`));
      // 더는 위치가 오지 않는다. 마지막 자리에 멈춘 채 남아 있지 않게 지운다.
      players.clear();
      if (joined) joined.onDisconnect(reason);
      else reject(new Error(reason));
    };
    connection.send(encodeJoin(nickname.slice(0, MAX_NICKNAME_LENGTH), worldId));
  });

  joined = { world, welcome, connection, players, onDisconnect: () => {} };
  return joined;
}
