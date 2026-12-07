package dev.viw.server.world

import dev.viw.server.net.PlayerInfo
import dev.viw.server.net.Pose
import dev.viw.server.net.ServerMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.coroutines.CoroutineContext

// 처음 들어온 플레이어가 서는 기둥. 클라이언트 로컬 월드의 스폰(32, 32)과 같은 자리다.
private const val SPAWN_X = 32
private const val SPAWN_Z = 32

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
 * @param generator 청크 생성을 돌릴 곳. 생성은 무거운 순수 계산이라 월드 코루틴 밖에서 돌린다.
 *                  테스트는 가상 시간 위에서 돌리려고 바꿔 끼운다.
 */
class WorldActor(
    val id: String,
    val seed: Int,
    private val scope: CoroutineScope,
    private val generator: CoroutineContext = Dispatchers.Default,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 월드에 들어오는 명령. 외부에서는 join, requestChunk 같은 함수를 통해서만 넣는다.
     */
    private sealed interface Command {
        data class Join(val player: Player) : Command
        data class Leave(val player: Player) : Command
        data class RequestChunk(val player: Player, val pos: ChunkPos) : Command
        data class SetBlock(val player: Player, val x: Int, val y: Int, val z: Int, val block: Byte) : Command
        data class Move(val player: Player, val pose: Pose) : Command

        /** 월드 코루틴 밖에서 생성을 마친 청크가 돌아오는 명령 */
        class ChunkGenerated(val chunk: Chunk) : Command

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

    // UNLIMITED: 넣는 쪽(WebSocket 스레드)은 코루틴이 아니라 기다릴 수 없으므로 항상 바로 들어가게 한다.
    // 대신 월드가 처리 속도보다 빨리 명령을 받으면 메모리에 쌓인다 (요청 수 제한은 아직 없다).
    private val inbox = Channel<Command>(Channel.UNLIMITED)

    // 생성 후 읽기만 하므로 여러 스레드가 동시에 청크를 생성해도 안전하다.
    private val noise = Noise(seed)
    private val chunks = HashMap<ChunkPos, Chunk>()
    private val members = HashMap<Int, Member>()
    // 청크 하나를 받아 간 플레이어들 = 그 청크의 블록 변경을 알려야 할 대상 (관심 영역)
    private val viewers = HashMap<ChunkPos, MutableSet<Member>>()
    // 생성 중인 청크와 그걸 기다리는 플레이어. 같은 청크를 여러 명이 요청해도 한 번만 생성한다.
    private val generating = HashMap<ChunkPos, MutableList<Member>>()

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
    }

    fun join(player: Player) = submit(Command.Join(player))

    fun leave(player: Player) = submit(Command.Leave(player))

    fun requestChunk(player: Player, cx: Int, cz: Int) = submit(Command.RequestChunk(player, ChunkPos(cx, cz)))

    fun setBlock(player: Player, x: Int, y: Int, z: Int, block: Byte) =
        submit(Command.SetBlock(player, x, y, z, block))

    fun move(player: Player, pose: Pose) = submit(Command.Move(player, pose))

    /**
     * 지금 월드의 블록을 읽는 함수. 이 호출 전에 넣은 명령이 모두 반영된 상태를 본다.
     * 아직 생성되지 않은 청크면 AIR다.
     */
    suspend fun blockAt(x: Int, y: Int, z: Int): Byte {
        val reply = CompletableDeferred<Byte>()
        submit(Command.BlockAt(x, y, z, reply))
        return reply.await()
    }

    private fun submit(command: Command) {
        // UNLIMITED 채널이라 실패하는 경우는 채널이 닫혔을 때(서버 종료 중)뿐이다.
        inbox.trySend(command)
    }

    // ---- 여기부터는 월드 코루틴 안에서만 실행된다 ----

    private fun handle(command: Command) {
        when (command) {
            is Command.Join -> onJoin(command.player)
            is Command.Leave -> onLeave(command.player)
            is Command.RequestChunk -> onRequestChunk(command.player, command.pos)
            is Command.SetBlock -> onSetBlock(command)
            is Command.Move -> onMove(command.player, command.pose)
            is Command.ChunkGenerated -> onChunkGenerated(command.chunk)
            is Command.BlockAt -> command.reply.complete(readBlock(command.x, command.y, command.z))
        }
    }

    private fun onJoin(player: Player) {
        val spawn = Pose(SPAWN_X + 0.5, spawnHeight().toDouble(), SPAWN_Z + 0.5, 0f, 0f)
        val member = Member(player, spawn)

        // 새로 온 플레이어에게는 이미 있던 사람들을, 이미 있던 사람들에게는 새로 온 플레이어를 알린다.
        // 둘 다 이 명령 안에서 하므로, 그 사이에 누가 들어오거나 나가서 한쪽만 아는 상태가 생기지 않는다.
        val others = members.values.map { it.info() }
        player.link.send(ServerMessage.welcome(player.id, seed, spawn.x, spawn.y, spawn.z, others))
        broadcast(ServerMessage.playerJoin(member.info()))

        members[player.id] = member
        log.info("{}(#{})이 월드 {}에 들어왔다 — 접속자 {}명", player.nickname, player.id, id, members.size)
    }

    private fun onLeave(player: Player) {
        val member = members.remove(player.id) ?: return
        for (pos in member.loaded) viewers[pos]?.remove(member)
        broadcast(ServerMessage.playerLeave(player.id))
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

        val chunk = chunks[pos]
        if (chunk != null) {
            deliver(member, chunk)
            return
        }

        val waiting = generating[pos]
        if (waiting != null) {
            waiting += member
            return
        }

        generating[pos] = mutableListOf(member)
        // 생성은 노이즈만 보는 순수 계산이라 월드 상태를 건드리지 않는다. 그래서 월드 코루틴 밖(generator)에서
        // 돌려도 안전하고, 그동안 월드는 다른 명령(다른 플레이어의 블록 변경 등)을 계속 처리한다.
        // 결과는 월드 상태에 직접 넣지 않고 명령으로 돌려보낸다 — 상태는 여전히 월드 코루틴만 바꾼다.
        scope.launch(generator) {
            inbox.send(Command.ChunkGenerated(Chunk.generate(pos.cx, pos.cz, noise)))
        }
    }

    private fun onChunkGenerated(generated: Chunk) {
        val pos = ChunkPos(generated.cx, generated.cz)
        // 생성하는 동안 다른 경로(스폰 계산)로 이미 만들어졌을 수 있다. 그쪽에는 블록 변경이 들어갔을 수 있으니 그걸 쓴다.
        val chunk = chunks.getOrPut(pos) { generated }
        val waiting = generating.remove(pos) ?: return
        for (member in waiting) {
            // 기다리는 동안 나간 플레이어에게는 보내지 않는다.
            if (members[member.player.id] === member) deliver(member, chunk)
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
        // loaded에 있으면 이미 생성돼 chunks에 들어 있다 (deliver는 chunks에 있는 청크만 보낸다).
        val chunk = chunks.getValue(pos)
        // mod는 결과가 항상 0 이상이다. `%`는 부호를 따라가서 -1 % 16 = -1이 된다.
        val lx = x.mod(CHUNK_SIZE)
        val lz = z.mod(CHUNK_SIZE)
        if (chunk.getBlock(lx, y, lz) == block) return
        chunk.setBlock(lx, y, lz, block)

        val update = ServerMessage.blockUpdate(x, y, z, block)
        // 요청한 본인에게도 보낸다. 본인 화면도 이 알림을 받아야 바뀐다.
        viewers[pos]?.forEach { it.player.link.send(update) }
    }

    private fun readBlock(x: Int, y: Int, z: Int): Byte =
        chunks[ChunkPos.ofBlock(x, z)]?.getBlock(x.mod(CHUNK_SIZE), y, z.mod(CHUNK_SIZE)) ?: BlockType.AIR

    /**
     * 스폰 기둥에서 가장 높은 블록 바로 위(발 높이)를 구하는 함수
     *
     * 접속 응답(Welcome)에 바로 넣어야 해서 이 청크 하나는 월드 코루틴 안에서 바로 생성한다.
     * 플레이어가 쌓거나 판 블록도 반영된다.
     */
    private fun spawnHeight(): Int {
        val pos = ChunkPos.ofBlock(SPAWN_X, SPAWN_Z)
        val chunk = chunks.getOrPut(pos) { Chunk.generate(pos.cx, pos.cz, noise) }
        val lx = SPAWN_X.mod(CHUNK_SIZE)
        val lz = SPAWN_Z.mod(CHUNK_SIZE)
        var y = WORLD_HEIGHT - 1
        while (y > 0 && chunk.getBlock(lx, y, lz) == BlockType.AIR) y--
        return y + 1
    }
}
