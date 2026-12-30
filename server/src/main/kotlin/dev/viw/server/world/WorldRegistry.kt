package dev.viw.server.world

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

// 서버를 끌 때 월드마다 남은 변경을 저장하며 기다리는 최대 시간. DB가 응답하지 않아도 종료가 영원히 멈추지 않게 한다.
private val SHUTDOWN_SAVE_TIMEOUT = 10.seconds

/**
 * 서버에 열린 월드들. 월드 id로 처음 접속하면 그때 연다
 *
 * 월드는 저장소(MySQL)에 남는다. 서버를 다시 시작해도 같은 id로 접속하면 같은 시드, 같은 블록의 월드다.
 *
 * 싱글톤 빈이라 여러 WebSocket 스레드가 동시에 get을 부른다. 그래서 이 맵만은 ConcurrentHashMap이다.
 * computeIfAbsent는 같은 id를 동시에 요청해도 월드를 한 번만 연다.
 */
@Component
class WorldRegistry(private val store: WorldStore) : DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 월드 코루틴과 전송 코루틴이 사는 범위
     *
     * SupervisorJob: 자식 코루틴 하나가 실패해도 형제(다른 월드, 다른 플레이어 전송)를 취소하지 않는다.
     * 기본 Job이면 한 월드의 예외가 서버의 모든 월드를 멈춘다.
     */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("worlds"))

    private val worlds = ConcurrentHashMap<String, WorldActor>()

    /**
     * id의 월드를 돌려준다. 처음이면 저장소에서 시드를 읽어(없으면 새로 만들어) 연다
     *
     * 시드를 읽는 DB 호출은 이 함수를 부른 접속 스레드에서 기다린다. 월드마다 처음 한 번뿐이라 감수한다.
     * 실패하면 예외가 그대로 나가고 맵에 아무것도 남지 않는다 — 다음 접속 때 다시 시도한다.
     */
    fun get(id: String): WorldActor = worlds.computeIfAbsent(id) {
        val seed = store.loadOrCreateWorld(id, Random.nextInt())
        log.info("월드 {}를 열었다 (시드 {})", id, seed)
        WorldActor(id, seed, scope, store)
    }

    /**
     * 스프링이 종료될 때 부른다. 월드마다 남은 변경을 저장한 뒤, 모든 월드와 전송 코루틴을 멈춘다
     *
     * 이때는 웹 서버가 먼저 멈춰 접속이 모두 끊긴 뒤다. 그래서 저장 뒤에 들어오는 변경은 없다.
     * 강제 종료(프로세스 kill, 전원 차단)에서는 불리지 않는다 — 마지막 주기 저장 뒤의 변경을 잃는다.
     */
    override fun destroy() {
        runBlocking {
            worlds.values.map { world ->
                async {
                    runCatching { withTimeout(SHUTDOWN_SAVE_TIMEOUT) { world.flush() } }
                        .onFailure { log.error("월드 {}를 저장하지 못하고 종료한다", world.id, it) }
                }
            }.awaitAll()
        }
        scope.cancel()
    }
}
