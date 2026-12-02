import { defineConfig } from 'vite';
import string from 'vite-plugin-string';

// 개발 중 게임 서버 주소. 8080을 쓸 수 없는 PC에서는 VIW_SERVER로 바꾼다.
const GAME_SERVER = process.env.VIW_SERVER ?? 'http://localhost:8080';

export default defineConfig({
  plugins: [string({ include: '**/*.wgsl', compress: false })],
  server: {
    // 페이지(5173)와 게임 서버(8080)는 포트가 달라 출처가 다르다. 개발 서버가 /ws를 대신 넘겨 주면
    // 브라우저는 같은 출처에만 접속하므로, 배포 환경(같은 주소 아래 /ws)과 접속 코드가 같아진다.
    proxy: {
      '/ws': { target: GAME_SERVER, ws: true },
    },
  },
});
