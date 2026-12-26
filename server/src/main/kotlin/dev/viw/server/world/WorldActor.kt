package dev.viw.server.world

import dev.viw.server.net.PlayerInfo
import dev.viw.server.net.Pose
import dev.viw.server.net.ServerMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// 처음 들어온 플레이어가 서는 기둥. 클라이언트 로컬 월드의 스폰(32, 32)과 같은 자리다.
private const val SPAWN_X = 32
private const val SPAWN_Z = 32

/**
 * 바뀐 청크와 플레이어 위치를 모아 저장하는 간격
 *
 * 블록이 바뀔 때마다 쓰면 블록을 연달아 부술 때 같은 청크(16KB)를 매번 다시 쓴다. 모아 두면 한 번이다.
 * 대신 서버가 갑자기 죽으면 마지막 저장 뒤의 변경(최대 이만큼)을 잃는다. 정상 종료 때는 남은 걸 모두 저장한다.
 */
val DEFAULT_SAVE_INTERVAL = 10.seconds

data class ChunkPos(val cx: Int, val cz: Int) {
    companion object {
        /**
         * 월드 블록 좌표가 속한 청크
         *
         * floorDiv는 음의 무한대 쪽으로 내림한다. 그냥 `/`는 0 쪽으로 버려서 x = -1이 청크 0이 돼 버린다.
         * TS의 Math.floor(x / 16)과 같은 결과다.
         */
        fun ofBlock(x: Int, z: Int) = ChunkPos(Math.floorDiv(x, CHUNK_SIZE), Math.floorDiv(z, CHUNK_SIZE))
    }
}

private val SPAWN_CHUNK = ChunkPos.ofBlock(SPAWN_X, SPAWN_Z)

/**
 * 월드 하나의 상태를 혼자 맡는 액터
 *
 * 블록, 청크, 접속자 목록은 이 클래스의 코루틴 하나만 읽고 쓴다. 다른 스레드(WebSocket 세션들)는
 * 상태를 직접 건드리지 않고 inbox에 명령을 넣기만 한다. 명령은 넣은 순서대로 하나씩 처리되므로
 * 잠금(lock) 없이도
 * - 두 플레이어가 같은 블록을 동시에 바꿔도 하나의 순서로 정리되고
 * - 모든 플레이어가 같은 순서로 BlockUpdate를 받는다.
 *
 * 그래서 아래 private 필드들은 HashMap 같은 평범한 컬렉션이다. 이 필드를 inbox 처리 바깥에서
 * 건드리는 코드가 생기면 그 순간 이 보장이 깨진다.
 *
 * 기다려야 하는 일(청크 생성, DB 읽기·쓰기)은 월드 코루틴 밖에서 하고, 결과를 명령으로 돌려받는다.
 * 월드 코루틴이 기다리는 동안에는 다른 플레이어의 명령도 처리되지 않기 때문이다.
 *
 * @param seed 이 월드의 시드. WorldRegistry가 저장소에서 읽어(처음이면 만들어) 넘긴다.
 * @param store 월드를 저장하고 불러오는 곳
 * @param generator 청크 생성을 돌릴 곳. 생성은 무거운 순수 계산이라 월드 코루틴 밖에서 돌린다.
 * @param io 저장소 호출을 돌릴 곳. DB 호출은 스레드를 붙잡고 기다리므로 그런 호출용 풀(IO)에서 돌린다.
 *           테스트는 generator와 io를 바꿔 끼워 가상 시간 위에서 돌린다.
 */
class WorldActor(
    val id: String,
    val seed: Int,
    private val scope: CoroutineScope,
    private val store: WorldStore,
    private val generator: CoroutineContext = Dispatchers.Default,
    private val io: CoroutineContext = Dispatchers.IO,
    saveInterval: Duration = DEFAULT_SAVE_INTERVAL,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 월드에 들어오는 명령. 외부에서는 join, requestChunk 같은 함수를 통해서만 넣는다.
     */
    private sealed interface Command {
        /** 플레이어가 보낸 명령. 그 플레이어가 아직 들어오는 중이면 들어온 뒤로 미룬다. */
        sealed interface FromPlayer : Command {
            val player: Player
        }

        data class Join(val player: Player) : Command
        data class Leave(val player: Player) : Command
        data class RequestChunk(override val player: Player, val pos: ChunkPos) : FromPlayer
        data class SetBlock(override val player: Player, val x: Int, val y: Int, val z: Int, val block: Byte) : FromPlayer
        data class Move(override val player: Player, val pose: Pose) : FromPlayer

        /** 저장된 위치를 읽고 돌아온 명령. pose가 null이면 처음 온 닉네임이다. error가 있으면 읽지 못했다. */
        class PlayerLoaded(val player: Player, val pose: Pose?, val error: Exception?) : Command

        /** 청크를 불러오거나 생성하고 돌아온 명령. chunk가 null이면 불러오지 못했다. */
        class ChunkLoaded(val pos: ChunkPos, val chunk: Chunk?) : Command

        /** 바뀐 것을 저장하라는 명령. done이 있으면 저장이 끝났을 때 알린다 (flush). */
        class Save(val done: CompletableDeferred<Unit>?) : Command

        /** 저장을 마치고 돌아온 명령. 실패했으면 저장하려던 것을 다시 저장 대상으로 돌린다. */
        class SaveDone(
            val chunks: List<ChunkSnapshot>,
            val players: List<PlayerSnapshot>,
            val waiters: List<CompletableDeferred<Unit>>,
            val error: Exception?,
        ) : Command

        /** 상태를 읽어 답을 돌려받는 명령 ("ask"). 답은 CompletableDeferred로 돌아간다. */
        class BlockAt(val x: Int, val y: Int, val z: Int, val reply: CompletableDeferred<Byte>) : Command
    }

    /**
     * 월드 안에서만 쓰는 플레이어별 상태
     * @property loaded 이 플레이어가 받아 간 청크. 블록 변경을 알릴 대상과 SetBlock 검증에 쓴다.
     * @property pose 마지막으로 받은 위치와 시선. 나중에 들어오는 플레이어에게 알려 줄 때 쓴다.
     */
    private class Member(val player: Player, var pose: Pose) {
        val loaded = HashSet<ChunkPos>()

        fun info() = PlayerInfo(player.id, player.nickname, pose)
    }

    /**
     * 들어오는 중인 플레이어. 저장된 위치를 읽는 동안 이 플레이어가 보낸 명령을 받은 순서대로 모아 둔다.
     *
     * 버리지 않고 모으는 이유: 세션 핸들러는 Join을 넣은 직후부터 이 플레이어의 다른 명령을 넣을 수 있다.
     * 지금 클라이언트는 Welcome을 받은 뒤에야 청크를 요청하지만, 그 순서에 기대면 클라이언트가 바뀔 때 조용히 깨진다.
     */
    private class Joining(val player: Player) {
        val deferred = mutableListOf<Command.FromPlayer>()
    }

    /** 불러오는 중인 청크를 기다리는 쪽 */
    private sealed interface ChunkWaiter {
        /** 이 청크를 요청한 플레이어 */
        class Deliver(val member: Member) : ChunkWaiter

        /** 스폰 기둥 높이를 알아야 Welcome을 보낼 수 있는, 처음 온 플레이어 */
        class Spawn(val joining: Joining) : ChunkWaiter
    }

    // UNLIMITED: 넣는 쪽(WebSocket 스레드)은 코루틴이 아니라 기다릴 수 없으므로 항상 바로 들어가게 한다.
    // 대신 월드가 처리 속도보다 빨리 명령을 받으면 메모리에 쌓인다 (요청 수 제한은 아직 없다).
    private val inbox = Channel<Command>(Channel.UNLIMITED)

    // 생성 후 읽기만 하므로 여러 스레드가 동시에 청크를 생성해도 안전하다.
    private val noise = Noise(seed)
    private val chunks = HashMap<ChunkPos, Chunk>()
    private val members = HashMap<Int, Member>()
    private val joining = HashMap<Int, Joining>()
    // 청크 하나를 받아 간 플레이어들 = 그 청크의 블록 변경을 알려야 할 대상 (관심 영역)
    private val viewers = HashMap<ChunkPos, MutableSet<Member>>()
    // 불러오는 중인 청크와 그걸 기다리는 쪽. 같은 청크를 여러 명이 요청해도 한 번만 불러온다.
    private val loading = HashMap<ChunkPos, MutableList<ChunkWaiter>>()

    // ---- 저장 ----
    // 마지막 저장 뒤에 바뀐 청크와 플레이어 위치. 같은 청크가 여러 번 바뀌어도 한 번만 저장한다.
    private val dirtyChunks = HashSet<ChunkPos>()
    private val dirtyPlayers = HashMap<String, Pose>()
    // 저장은 한 번에 하나만 한다. 두 저장이 동시에 진행되면 늦게 시작한 저장(새 상태)이 먼저 끝나고,
    // 먼저 시작한 저장(옛 상태)이 그 위를 덮어쓸 수 있다.
    private var saving = false
    // 진행 중인 저장에 실린 플레이어 위치. 아직 DB에 없을 수 있으므로, 그 사이 다시 들어온 플레이어는 여기서 찾는다.
    private var savingPlayers: Map<String, Pose> = emptyMap()
    // 다음 저장이 끝나기를 기다리는 flush 호출들
    private val saveWaiters = mutableListOf<CompletableDeferred<Unit>>()

    // Kotlin은 프로퍼티와 init 블록을 선언 순서대로 초기화한다. 이 init은 다른 스레드에서 도는 코루틴을
    // 시작하므로, 그 코루틴이 쓰는 필드는 모두 이 위에 선언해야 한다. 아래에 두면 초기화 전 값(null)을 볼 수 있다.
    init {
        scope.launch {
            for (command in inbox) {
                // 명령 하나가 예외를 던져도 루프가 끝나면 안 된다. 끝나면 월드 전체가 멈춘다.
                try {
                    handle(command)
                } catch (e: Exception) {
                    log.error("월드 {}에서 명령 {}을 처리하지 못했다", id, command, e)
                }
            }
        }
        // 주기적인 저장도 명령으로 넣는다. 저장할 내용을 고르는 일은 상태를 읽는 일이라 월드 코루틴이 해야 한다.
        scope.launch {
            while (true) {
                delay(saveInterval)
                inbox.send(Command.Save(null))
            }
        }
    }

    fun join(player: Player) = submit(Command.Join(player))

    fun leave(player: Player) = submit(Command.Leave(player))

    fun requestChunk(player: Player, cx: Int, cz: Int) = submit(Command.RequestChunk(player, ChunkPos(cx, cz)))

    fun setBlock(player: Player, x: Int, y: Int, z: Int, block: Byte) =
        submit(Command.SetBlock(player, x, y, z, block))

    fun move(player: Player, pose: Pose) = submit(Command.Move(player, pose))

    /**
     * 지금 월드의 블록을 읽는 함수. 이 호출 전에 넣은 명령이 모두 반영된 상태를 본다.
     * 아직 불러오지 않은 청크면 AIR다.
     */
    suspend fun blockAt(x: Int, y: Int, z: Int): Byte {
        val reply = CompletableDeferred<Byte>()
        submit(Command.BlockAt(x, y, z, reply))
        return reply.await()
    }

    /**
     * 이 호출 전에 바뀐 것을 모두 저장하고, 저장이 끝날 때까지 기다리는 함수. 서버를 끌 때 부른다.
     * @throws Exception 저장에 실패하면 그 예외
     */
    suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        submit(Command.Save(done))
        done.await()
    }

    private fun submit(command: Command) {
        // UNLIMITED 채널이라 실패하는 경우는 채널이 닫혔을 때(서버 종료 중)뿐이다.
        inbox.trySend(command)
    }

    // ---- 여기부터는 월드 코루틴 안에서만 실행된다 ----

    private fun handle(command: Command) {
        if (command is Command.FromPlayer) {
            val pending = joining[command.player.id]
            if (pending != null) {
                pending.deferred += command
                return
            }
        }
        when (command) {
            is Command.Join -> onJoin(command.player)
            is Command.Leave -> onLeave(command.player)
            is Command.RequestChunk -> onRequestChunk(command.player, command.pos)
            is Command.SetBlock -> onSetBlock(command)
            is Command.Move -> onMove(command.player, command.pose)
            is Command.PlayerLoaded -> onPlayerLoaded(command)
            is Command.ChunkLoaded -> onChunkLoaded(command.pos, command.chunk)
            is Command.Save -> onSave(command.done)
            is Command.SaveDone -> onSaveDone(command)
            is Command.BlockAt -> command.reply.complete(readBlock(command.x, command.y, command.z))
        }
    }

    /**
     * 플레이어를 들어오는 중으로 등록하고, 이 닉네임이 마지막으로 있던 곳을 찾는 함수
     *
     * Welcome은 위치를 알아야 보낼 수 있다. 위치는 아직 저장되지 않은 것(메모리)부터 찾고, 없으면 DB를 읽는다.
     * 순서가 반대면 방금 나갔다 다시 들어온 플레이어가 DB에 남은 옛 위치로 돌아간다.
     */
    private fun onJoin(player: Player) {
        // 같은 닉네임이 둘이면 저장할 때 서로의 위치를 덮어쓴다. 나중에 온 쪽을 돌려보낸다.
        val taken = members.values.any { it.player.nickname == player.nickname } ||
            joining.values.any { it.player.nickname == player.nickname }
        if (taken) {
            log.info("{}(#{})은 이미 월드 {}에 있는 닉네임이라 돌려보낸다", player.nickname, player.id, id)
            player.link.disconnect("이미 접속 중인 닉네임이다")
            return
        }

        val pending = Joining(player)
        joining[player.id] = pending

        val unsaved = dirtyPlayers[player.nickname] ?: savingPlayers[player.nickname]
        if (unsaved != null) {
            finishJoin(pending, unsaved)
            return
        }
        scope.launch(io) {
            val loaded = try {
                Command.PlayerLoaded(player, store.loadPlayer(id, player.nickname), null)
            } catch (e: Exception) {
                Command.PlayerLoaded(player, null, e)
            }
            inbox.send(loaded)
        }
    }

    private fun onPlayerLoaded(command: Command.PlayerLoaded) {
        val player = command.player
        // 읽는 동안 나갔으면 joining에서 이미 빠졌다.
        val pending = joining[player.id] ?: return
        when {
            command.error != null -> {
                log.error("월드 {}에서 {}의 저장된 위치를 읽지 못했다", id, player.nickname, command.error)
                joining.remove(player.id)
                // 스폰에 세우고 계속하게 하면, 이 플레이어가 움직인 위치가 저장되면서 DB의 원래 위치를 덮어쓴다.
                player.link.disconnect("저장된 위치를 읽지 못했다")
            }
            command.pose != null -> finishJoin(pending, command.pose)
            else -> withChunk(SPAWN_CHUNK, ChunkWaiter.Spawn(pending))
        }
    }

    /**
     * 들어오는 중이던 플레이어를 월드에 넣는 함수
     *
     * 새로 온 플레이어에게는 이미 있던 사람들을, 이미 있던 사람들에게는 새로 온 플레이어를 알린다.
     * 둘 다 이 명령 안에서 하므로, 그 사이에 누가 들어오거나 나가서 한쪽만 아는 상태가 생기지 않는다.
     */
    private fun finishJoin(pending: Joining, pose: Pose) {
        val player = pending.player
        joining.remove(player.id)
        val member = Member(player, pose)

        val others = members.values.map { it.info() }
        player.link.send(ServerMessage.welcome(player.id, seed, pose, others))
        broadcast(ServerMessage.playerJoin(member.info()))

        members[player.id] = member
        log.info("{}(#{})이 월드 {}에 들어왔다 — 접속자 {}명", player.nickname, player.id, id, members.size)

        // 들어오는 동안 미뤄 둔 명령을 받은 순서대로 처리한다. 이제 joining에 없으므로 바로 처리된다.
        pending.deferred.forEach(::handle)
    }

    private fun onLeave(player: Player) {
        // 들어오는 중에 나갔다. 아직 아무에게도 알리지 않았으니 알릴 것도, 저장할 위치도 없다.
        if (joining.remove(player.id) != null) return

        val member = members.remove(player.id) ?: return
        for (pos in member.loaded) viewers[pos]?.remove(member)
        broadcast(ServerMessage.playerLeave(player.id))
        // 마지막 위치는 Move를 받을 때마다 dirtyPlayers에 들어가 있다. 다음 저장 때 함께 저장된다.
        log.info("{}(#{})이 월드 {}에서 나갔다 — 접속자 {}명", player.nickname, player.id, id, members.size)
    }

    /**
     * 받은 위치를 기억하고 다른 플레이어들에게 그대로 중계하는 함수
     *
     * 서버는 위치를 검증하지 않고 믿는다 (벽 통과, 순간 이동을 막지 않는다). 다만 숫자가 아닌 값은
     * 받는 쪽의 행렬 계산을 망가뜨리므로 거른다.
     *
     * 받는 즉시 중계한다. 플레이어가 많아지면 일정 주기(틱)마다 모아 보내는 편이 메시지 수가 적다.
     */
    private fun onMove(player: Player, pose: Pose) {
        val member = members[player.id] ?: return
        if (!pose.isFinite()) return
        member.pose = pose
        dirtyPlayers[player.nickname] = pose
        broadcast(ServerMessage.playerState(player.id, pose), except = member)
    }

    /** 이 월드의 모든 플레이어에게 보내는 함수. except는 빼고 보낸다. */
    private fun broadcast(message: ByteArray, except: Member? = null) {
        for (member in members.values) {
            if (member !== except) member.player.link.send(message)
        }
    }

    private fun onRequestChunk(player: Player, pos: ChunkPos) {
        val member = members[player.id] ?: return
        withChunk(pos, ChunkWaiter.Deliver(member))
    }

    /**
     * 청크가 메모리에 있으면 바로 waiter에게 넘기고, 없으면 불러오기를 시작하는 함수
     *
     * 불러오기는 저장된 청크를 먼저 찾고, 없으면 시드로 생성한다. 둘 다 월드 상태를 건드리지 않는 일이라
     * 월드 코루틴 밖에서 돌려도 안전하고, 그동안 월드는 다른 명령을 계속 처리한다.
     * 결과는 월드 상태에 직접 넣지 않고 명령으로 돌려보낸다 — 상태는 여전히 월드 코루틴만 바꾼다.
     */
    private fun withChunk(pos: ChunkPos, waiter: ChunkWaiter) {
        val chunk = chunks[pos]
        if (chunk != null) {
            onChunkReady(waiter, chunk)
            return
        }

        val waiting = loading[pos]
        if (waiting != null) {
            waiting += waiter
            return
        }

        loading[pos] = mutableListOf(waiter)
        scope.launch(io) {
            val loaded = try {
                store.loadChunk(id, pos.cx, pos.cz)?.let { decodeChunk(pos.cx, pos.cz, it) }
                    ?: withContext(generator) { Chunk.generate(pos.cx, pos.cz, noise) }
            } catch (e: Exception) {
                log.error("월드 {}의 청크 ({}, {})를 불러오지 못했다", id, pos.cx, pos.cz, e)
                null
            }
            inbox.send(Command.ChunkLoaded(pos, loaded))
        }
    }

    private fun onChunkLoaded(pos: ChunkPos, chunk: Chunk?) {
        val waiting = loading.remove(pos) ?: return
        if (chunk == null) {
            // 불러오지 못한 청크 대신 새로 생성한 청크를 쓰면, 그 청크가 바뀌어 저장될 때 DB의 원래 블록을 덮어쓴다.
            // 기다리던 플레이어를 내보낸다. 다음에 누가 요청하면 다시 불러온다.
            for (waiter in waiting) {
                val player = when (waiter) {
                    is ChunkWaiter.Deliver -> waiter.member.player
                    is ChunkWaiter.Spawn -> waiter.joining.player.also { joining.remove(it.id) }
                }
                player.link.disconnect("월드를 불러오지 못했다")
            }
            return
        }
        chunks[pos] = chunk
        for (waiter in waiting) onChunkReady(waiter, chunk)
    }

    private fun onChunkReady(waiter: ChunkWaiter, chunk: Chunk) {
        // 기다리는 동안 나간 플레이어는 건너뛴다. 같은 id로 다시 들어오는 일은 없지만, 객체가 같은지로 확인한다.
        when (waiter) {
            is ChunkWaiter.Deliver -> if (members[waiter.member.player.id] === waiter.member) deliver(waiter.member, chunk)
            is ChunkWaiter.Spawn -> if (joining[waiter.joining.player.id] === waiter.joining) {
                finishJoin(waiter.joining, spawnPose(chunk))
            }
        }
    }

    /**
     * 청크를 보내고, 이 플레이어를 그 청크의 블록 변경을 받을 대상으로 등록하는 함수
     *
     * 두 일이 같은 명령 안에서 일어나야 한다. 사이에 다른 명령이 끼면, 보낸 청크에는 없고
     * 알림도 받지 못한 블록 변경이 생긴다.
     */
    private fun deliver(member: Member, chunk: Chunk) {
        val pos = ChunkPos(chunk.cx, chunk.cz)
        member.loaded += pos
        viewers.getOrPut(pos) { HashSet() } += member
        member.player.link.send(ServerMessage.chunkData(chunk.cx, chunk.cz, encodeChunk(chunk.blocks)))
    }

    private fun onSetBlock(command: Command.SetBlock) {
        val (player, x, y, z, block) = command
        val member = members[player.id] ?: return

        val rejection = when {
            y < 1 || y >= WORLD_HEIGHT -> "높이 범위 밖 (y=0은 바닥이라 바꿀 수 없다)"
            !BlockType.isValid(block) -> "없는 블록 번호 $block"
            ChunkPos.ofBlock(x, z) !in member.loaded -> "받아 가지 않은 청크"
            else -> null
        }
        if (rejection != null) {
            // 클라이언트는 예측 없이 서버 응답만 반영하므로, 거절하면 아무것도 보내지 않아도 화면이 맞는다.
            log.warn("{}(#{})의 블록 변경 ({}, {}, {}) 거절: {}", player.nickname, player.id, x, y, z, rejection)
            return
        }

        val pos = ChunkPos.ofBlock(x, z)
        // loaded에 있으면 이미 불러와 chunks에 들어 있다 (deliver는 chunks에 있는 청크만 보낸다).
        val chunk = chunks.getValue(pos)
        // mod는 결과가 항상 0 이상이다. `%`는 부호를 따라가서 -1 % 16 = -1이 된다.
        val lx = x.mod(CHUNK_SIZE)
        val lz = z.mod(CHUNK_SIZE)
        if (chunk.getBlock(lx, y, lz) == block) return
        chunk.setBlock(lx, y, lz, block)
        dirtyChunks += pos

        val update = ServerMessage.blockUpdate(x, y, z, block)
        // 요청한 본인에게도 보낸다. 본인 화면도 이 알림을 받아야 바뀐다.
        viewers[pos]?.forEach { it.player.link.send(update) }
    }

    private fun readBlock(x: Int, y: Int, z: Int): Byte =
        chunks[ChunkPos.ofBlock(x, z)]?.getBlock(x.mod(CHUNK_SIZE), y, z.mod(CHUNK_SIZE)) ?: BlockType.AIR

    /**
     * 스폰 기둥에서 가장 높은 블록 바로 위(발 높이)에 선 포즈를 구하는 함수
     *
     * 플레이어가 쌓거나 판 블록도 반영된다. 저장된 스폰 청크를 불러온 뒤에 부르기 때문이다.
     */
    private fun spawnPose(spawnChunk: Chunk): Pose {
        val lx = SPAWN_X.mod(CHUNK_SIZE)
        val lz = SPAWN_Z.mod(CHUNK_SIZE)
        var y = WORLD_HEIGHT - 1
        while (y > 0 && spawnChunk.getBlock(lx, y, lz) == BlockType.AIR) y--
        return Pose(SPAWN_X + 0.5, (y + 1).toDouble(), SPAWN_Z + 0.5, 0f, 0f)
    }

    private fun onSave(done: CompletableDeferred<Unit>?) {
        if (done != null) saveWaiters += done
        // 진행 중인 저장이 끝나면 onSaveDone이 이어서 저장한다. 주기 저장이면 다음 주기에 한다.
        if (saving) return
        startSave()
    }

    /**
     * 바뀐 청크와 플레이어 위치를 지금 상태로 복사해 저장을 시작하는 함수
     *
     * 복사는 월드 코루틴 안에서 한다. 저장이 진행되는 동안 월드가 같은 청크를 또 바꿔도 저장되는 내용은
     * 이 순간의 상태로 고정되고, 그 뒤의 변경은 다시 dirty가 되어 다음 저장에 실린다.
     */
    private fun startSave() {
        val waiters = saveWaiters.toList()
        saveWaiters.clear()
        if (dirtyChunks.isEmpty() && dirtyPlayers.isEmpty()) {
            waiters.forEach { it.complete(Unit) }
            return
        }

        val chunkSnapshots = dirtyChunks.map { ChunkSnapshot(it.cx, it.cz, encodeChunk(chunks.getValue(it).blocks)) }
        val playerSnapshots = dirtyPlayers.map { (nickname, pose) -> PlayerSnapshot(nickname, pose) }
        dirtyChunks.clear()
        dirtyPlayers.clear()
        saving = true
        savingPlayers = playerSnapshots.associate { it.nickname to it.pose }

        scope.launch(io) {
            val error = try {
                store.save(id, chunkSnapshots, playerSnapshots)
                null
            } catch (e: Exception) {
                e
            }
            inbox.send(Command.SaveDone(chunkSnapshots, playerSnapshots, waiters, error))
        }
    }

    private fun onSaveDone(command: Command.SaveDone) {
        saving = false
        savingPlayers = emptyMap()

        val error = command.error
        if (error == null) {
            log.debug("월드 {} 저장 — 청크 {}개, 플레이어 {}명", id, command.chunks.size, command.players.size)
            command.waiters.forEach { it.complete(Unit) }
        } else {
            log.error("월드 {}를 저장하지 못했다. 다음 저장 때 다시 시도한다", id, error)
            // 청크는 위치만 돌려놓는다. 다음 저장은 그때의 최신 블록을 다시 복사한다.
            for (chunk in command.chunks) dirtyChunks += ChunkPos(chunk.cx, chunk.cz)
            // 그 사이 더 새 위치가 들어왔으면 그쪽을 남긴다.
            for ((nickname, pose) in command.players) dirtyPlayers.putIfAbsent(nickname, pose)
            command.waiters.forEach { it.completeExceptionally(error) }
        }

        if (saveWaiters.isNotEmpty()) startSave()
    }
}
