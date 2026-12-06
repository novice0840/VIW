package dev.viw.server.net

import org.springframework.context.annotation.Configuration
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry

/**
 * /ws 경로에 게임 핸들러를 연결한다
 *
 * 핸들러는 생성자로 주입받는다 — 스프링이 GameWebSocketHandler 빈을 먼저 만들어 넣어 준다.
 */
@Configuration
@EnableWebSocket
class WebSocketConfig(private val handler: GameWebSocketHandler) : WebSocketConfigurer {
    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry.addHandler(handler, "/ws")
            // 기본값은 같은 출처(Origin = Host)만 허용이다. 페이지를 어디서 열든 접속할 수 있게 모두 허용한다.
            // 출처 검사가 막는 공격(CSWSH)은 브라우저가 쿠키를 자동으로 실어 보내는 인증을 노린다.
            // 이 서버는 쿠키 인증이 없어서 남의 페이지가 접속해도 얻는 권한이 직접 접속과 같다.
            // 쿠키 기반 인증을 붙이면 허용 출처를 좁혀야 한다.
            .setAllowedOriginPatterns("*")
    }
}
