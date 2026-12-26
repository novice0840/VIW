// Vite의 ?raw 가져오기 — 파일 내용을 문자열로 받는다. 테스트에서 index.html을 읽을 때 쓴다.
declare module '*?raw' {
  const src: string;
  export default src;
}
