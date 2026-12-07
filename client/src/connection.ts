import { decodeServerMessage, type ServerMessage } from './protocol';

/**
 * @description 게임 서버와의 WebSocket 연결 하나
 *
 * 바이트를 메시지로 바꾸는 일까지만 한다. 받은 메시지로 무엇을 할지는 onMessage를 정하는 쪽(remoteWorld)이 맡는다.
 */
export class ServerConnection {
  /** 서버가 보낸 메시지가 도착할 때마다 불린다 */
  onMessage: (message: ServerMessage) => void = () => {};
  /** 연결이 끊기면 한 번 불린다. 서버가 끊었든, 네트워크가 끊겼든 같다. */
  onClose: (reason: string) => void = () => {};

  private constructor(private readonly socket: WebSocket) {
    socket.addEventListener('message', (e: MessageEvent<ArrayBuffer>) => {
      let message: ServerMessage;
      try {
        message = decodeServerMessage(e.data);
      } catch (err) {
        // 읽을 수 없는 메시지를 건너뛰고 계속하면, 그 뒤 상태가 서버와 어긋난 채로 이어진다. 연결을 끊는다.
        console.error('서버 메시지를 읽지 못해 연결을 끊는다', err);
        socket.close();
        return;
      }
      this.onMessage(message);
    });
    // 'error' 이벤트는 이유를 알려 주지 않고, 그 뒤에 항상 'close'가 온다. 그래서 close만 듣는다.
    socket.addEventListener('close', (e) => this.onClose(e.reason || `코드 ${e.code}`));
  }

  /**
   * @description 서버에 접속하는 함수. 연결이 열리면 resolve된다
   * @param url ws:// 또는 wss:// 주소
   */
  static open(url: string): Promise<ServerConnection> {
    return new Promise((resolve, reject) => {
      const socket = new WebSocket(url);
      // 기본값 'blob'이면 메시지마다 Blob을 비동기로 다시 읽어야 한다. ArrayBuffer로 받으면 바로 DataView를 씌울 수 있다.
      socket.binaryType = 'arraybuffer';
      const fail = () => reject(new Error(`${url}에 접속하지 못했다`));
      socket.addEventListener('close', fail);
      socket.addEventListener(
        'open',
        () => {
          socket.removeEventListener('close', fail);
          resolve(new ServerConnection(socket));
        },
        { once: true },
      );
    });
  }

  send(bytes: Uint8Array) {
    // 끊긴 뒤에 보내면 브라우저가 조용히 버리면서 콘솔 경고만 남긴다. 끊김은 onClose가 따로 알린다.
    if (this.socket.readyState === WebSocket.OPEN) this.socket.send(bytes);
  }
}
