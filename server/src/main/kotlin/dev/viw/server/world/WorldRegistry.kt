package dev.viw.server.world

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * 서버에 열린 월드들. 월드 id로 처음 접속하면 그때 만든다
 *
 * 월드는 메모리에만 있다. 서버를 다시 시작하면 사라지고, 같은 id로 접속하면 새 시드의 새 월드가 된다 (저장은 #31).
 *
 * 싱글톤 빈이라 여러 WebSocket 스레드가 동시에 get을 부른다. 그래서 이 맵만은 ConcurrentHashMap이다.
 * computeIfAbsent는 같은 id를 동시에 요청해도 월드를 한 번만 만든다.
 */
@Component
class WorldRegistry : DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 월드 코루틴과 전송 코루틴이 사는 범위
     *
     * SupervisorJob: 자식 코루틴 하나가 실패해도 형제(다른 월드, 다른 플레이어 전송)를 취소하지 않는다.
     * 기본 Job이면 한 월드의 예외가 서버의 모든 월드를 멈춘다.
     */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("worlds"))

    private val worlds = ConcurrentHashMap<String, WorldActor>()

    fun get(id: String): WorldActor = worlds.computeIfAbsent(id) {
        val seed = Random.nextInt()
        log.info("월드 {}를 시드 {}로 만들었다", id, seed)
        WorldActor(id, seed, scope)
    }

    /** 스프링이 종료될 때 부른다. 모든 월드와 전송 코루틴을 멈춘다. */
    override fun destroy() {
        scope.cancel()
    }
}
