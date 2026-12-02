package dev.viw.server.world

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// 청크 생성 규칙. client/src/chunk.ts의 생성 부분을 그대로 옮긴 것이다 (메시 생성은 클라이언트에만 있다).
// 상수 하나만 달라도 지형이 어긋나므로, 생성 규칙을 바꿀 때는 양쪽을 함께 바꾸고
// client에서 `npm run gen:terrain-golden`으로 fixture를 다시 만든다.

const val CHUNK_SIZE = 16
const val WORLD_HEIGHT = 64

// 청크 하나의 블록 수 = 블록 배열의 길이 (블록 하나 = 1바이트)
const val CHUNK_VOLUME = CHUNK_SIZE * WORLD_HEIGHT * CHUNK_SIZE

private const val SEA_LEVEL = 20
private const val DIRT_DEPTH = 4

private const val TREE_CHANCE = 0.03
private const val TREE_MIN_TRUNK = 4
private const val TREE_MAX_TRUNK = 6
private const val LEAF_RADIUS = 2
private const val TREE_MIN_GAP = 4
private const val CHANNEL_TREE_PLACE = 1
private const val CHANNEL_TREE_HEIGHT = 2

private const val CHEESE_THRESHOLD = 0.4
private const val CHEESE_SCALE_XZ = 0.05
private const val CHEESE_SCALE_Y = 0.09
private const val CHEESE_MIN_DEPTH = 6

private const val SPAGHETTI_WIDTH_BASE = 0.08
private const val SPAGHETTI_WIDTH_VARIATION = 0.08
private const val SPAGHETTI_THICKNESS_SCALE = 0.012
private const val SPAGHETTI_SCALE_XZ = 0.02
private const val SPAGHETTI_SCALE_Y = 0.035
private const val SPAGHETTI_OFFSET_A = 71.3
private const val SPAGHETTI_OFFSET_B = 157.9
private const val SPAGHETTI_OFFSET_THICKNESS = 233.7

private fun surfaceBlock(height: Int): Byte = when {
    height > SEA_LEVEL + 1 -> BlockType.SNOW
    height <= SEA_LEVEL - 2 -> BlockType.SAND
    else -> BlockType.GRASS
}

/**
 * 월드 좌표 (wx, y, wz)가 동굴(파낼 칸)인지 판정하는 함수
 *
 * 좌표, 지형 높이, 월드 노이즈만 보고 답하는 순수 함수다. 자세한 설명은 chunk.ts의 isCave에 있다.
 */
private fun isCave(noise: Noise, wx: Int, y: Int, wz: Int, ground: Int): Boolean {
    if (y < 1 || y >= ground) return false

    // Kotlin의 &&도 TS처럼 앞이 거짓이면 뒤를 계산하지 않는다 — 얕은 곳에서는 노이즈 계산을 건너뛴다.
    val cheese = y < ground - CHEESE_MIN_DEPTH &&
        noise.noise3d(wx * CHEESE_SCALE_XZ, y * CHEESE_SCALE_Y, wz * CHEESE_SCALE_XZ) > CHEESE_THRESHOLD
    if (cheese) return true

    val t = SPAGHETTI_THICKNESS_SCALE
    val width = SPAGHETTI_WIDTH_BASE +
        noise.noise3d(wx * t + SPAGHETTI_OFFSET_THICKNESS, y * t, wz * t) * SPAGHETTI_WIDTH_VARIATION

    val sx = wx * SPAGHETTI_SCALE_XZ
    val sy = y * SPAGHETTI_SCALE_Y
    val sz = wz * SPAGHETTI_SCALE_XZ
    return abs(noise.noise3d(sx + SPAGHETTI_OFFSET_A, sy, sz)) < width &&
        abs(noise.noise3d(sx, sy, sz + SPAGHETTI_OFFSET_B)) < width
}

private fun columnBlock(y: Int, height: Int, surface: Byte): Byte = when {
    y == 0 -> BlockType.STONE // 최하단은 항상 돌
    y == height - 1 -> surface
    y >= height - DIRT_DEPTH -> BlockType.DIRT
    else -> BlockType.STONE
}

/**
 * 16 × 64 × 16 블록 기둥 하나
 *
 * blocks의 순서(index = y * 256 + z * 16 + x)는 클라이언트와 같다. 이 배열이 그대로
 * 클라이언트로 전송되므로 순서가 다르면 블록이 엉뚱한 자리에 놓인다.
 */
class Chunk(
    val cx: Int,
    val cz: Int,
    val blocks: ByteArray = ByteArray(CHUNK_VOLUME),
) {
    init {
        // require는 조건이 거짓이면 IllegalArgumentException을 던진다 — TS의 생성자 검사와 같은 역할
        require(blocks.size == CHUNK_VOLUME) { "청크 블록 수가 ${blocks.size}개다 (${CHUNK_VOLUME}개여야 한다)" }
    }

    // companion object 안의 함수는 인스턴스 없이 Chunk.generate(...)로 부른다 — TS의 static 메서드에 해당한다.
    companion object {
        /**
         * 월드 노이즈로 (cx, cz) 청크를 새로 생성하는 함수
         *
         * 같은 시드의 노이즈면 같은 좌표에 항상 같은 청크가 나오고, 클라이언트가 만든 청크와도 같다.
         */
        fun generate(cx: Int, cz: Int, noise: Noise): Chunk {
            val chunk = Chunk(cx, cz)
            chunk.generate(noise)
            return chunk
        }
    }

    fun getBlock(x: Int, y: Int, z: Int): Byte {
        if (x < 0 || x >= CHUNK_SIZE || y < 0 || y >= WORLD_HEIGHT || z < 0 || z >= CHUNK_SIZE) {
            return BlockType.AIR
        }
        return blocks[idx(x, y, z)]
    }

    fun setBlock(x: Int, y: Int, z: Int, type: Byte) {
        blocks[idx(x, y, z)] = type
    }

    private fun idx(x: Int, y: Int, z: Int): Int = y * CHUNK_SIZE * CHUNK_SIZE + z * CHUNK_SIZE + x

    private fun generate(noise: Noise) {
        val heights = generateTerrain(noise)
        carveCaves(noise, heights)
        placeTrees(noise, heights)
    }

    /**
     * 높이맵으로 기둥마다 땅을 채우는 함수
     * @return 기둥별 지형 높이 (index = z * CHUNK_SIZE + x). 표면 블록은 height - 1에 있다.
     */
    private fun generateTerrain(noise: Noise): IntArray {
        val wx = cx * CHUNK_SIZE
        val wz = cz * CHUNK_SIZE
        val heights = IntArray(CHUNK_SIZE * CHUNK_SIZE)

        for (x in 0 until CHUNK_SIZE) {
            for (z in 0 until CHUNK_SIZE) {
                val worldX = wx + x
                val worldZ = wz + z

                val baseHeight = noise.fbm(worldX * 0.01, worldZ * 0.01, 5, 2.0, 0.5)
                val height = floor(SEA_LEVEL + baseHeight * 18).toInt()
                val clampedHeight = max(1, min(WORLD_HEIGHT - 1, height))

                val surface = surfaceBlock(clampedHeight)
                for (y in 0 until clampedHeight) {
                    setBlock(x, y, z, columnBlock(y, clampedHeight, surface))
                }
                heights[z * CHUNK_SIZE + x] = clampedHeight
            }
        }

        return heights
    }

    private fun carveCaves(noise: Noise, heights: IntArray) {
        for (z in 0 until CHUNK_SIZE) {
            for (x in 0 until CHUNK_SIZE) {
                val wx = cx * CHUNK_SIZE + x
                val wz = cz * CHUNK_SIZE + z
                val ground = heights[z * CHUNK_SIZE + x]

                for (y in 1 until ground) {
                    if (isCave(noise, wx, y, wz, ground)) setBlock(x, y, z, BlockType.AIR)
                }
            }
        }
    }

    /**
     * 잔디 표면 위에 나무를 심는 함수
     *
     * 간격 검사가 "먼저 심은 나무"를 기준으로 하므로 순회 순서(z 바깥, x 안쪽)까지 TS와 같아야 한다.
     * 순서가 바뀌면 탈락하는 나무가 달라진다.
     */
    private fun placeTrees(noise: Noise, heights: IntArray) {
        val planted = mutableListOf<Pair<Int, Int>>()

        for (z in LEAF_RADIUS until CHUNK_SIZE - LEAF_RADIUS) {
            for (x in LEAF_RADIUS until CHUNK_SIZE - LEAF_RADIUS) {
                val wx = cx * CHUNK_SIZE + x
                val wz = cz * CHUNK_SIZE + z
                if (noise.hash2d(wx, wz, CHANNEL_TREE_PLACE) >= TREE_CHANCE) continue

                val ground = heights[z * CHUNK_SIZE + x]
                if (surfaceBlock(ground) != BlockType.GRASS) continue
                if (isCave(noise, wx, ground - 1, wz, ground)) continue // 표면이 파이는 동굴 입구 자리

                val tooClose = planted.any { (px, pz) -> max(abs(px - x), abs(pz - z)) < TREE_MIN_GAP }
                if (tooClose) continue

                val trunk = TREE_MIN_TRUNK +
                    floor(noise.hash2d(wx, wz, CHANNEL_TREE_HEIGHT) * (TREE_MAX_TRUNK - TREE_MIN_TRUNK + 1)).toInt()
                if (ground + trunk >= WORLD_HEIGHT) continue

                placeTree(x, ground, z, trunk, heights)
                planted.add(x to z)
            }
        }
    }

    private fun placeTree(x: Int, ground: Int, z: Int, trunk: Int, heights: IntArray) {
        val top = ground + trunk - 1

        for (y in ground..top) {
            setBlock(x, y, z, BlockType.WOOD)
        }

        placeLeafLayer(x, top - 2, z, LEAF_RADIUS, true, heights) // 5×5, 모서리 제외
        placeLeafLayer(x, top - 1, z, LEAF_RADIUS, true, heights) // 5×5, 모서리 제외
        placeLeafLayer(x, top, z, 1, false, heights) // 3×3
        placeLeafLayer(x, top + 1, z, 1, true, heights) // + 모양
    }

    private fun placeLeafLayer(x: Int, y: Int, z: Int, radius: Int, cutCorners: Boolean, heights: IntArray) {
        for (dz in -radius..radius) {
            for (dx in -radius..radius) {
                if (cutCorners && abs(dx) == radius && abs(dz) == radius) continue
                if (y < heights[(z + dz) * CHUNK_SIZE + (x + dx)]) continue
                if (getBlock(x + dx, y, z + dz) != BlockType.AIR) continue
                setBlock(x + dx, y, z + dz, BlockType.LEAVES)
            }
        }
    }
}
