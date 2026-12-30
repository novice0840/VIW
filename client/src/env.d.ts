// 빌드할 때 Vite가 값으로 바꿔 넣는 환경 변수. VITE_로 시작하는 것만 클라이언트 코드에 들어온다.
interface ImportMetaEnv {
  /** 서버 주소를 비웠을 때 접속할 게임 서버 (`호스트` 또는 `wss://…`). 없으면 페이지와 같은 호스트 */
  readonly VITE_GAME_SERVER?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
