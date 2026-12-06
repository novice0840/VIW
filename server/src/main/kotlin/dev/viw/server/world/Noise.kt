package dev.viw.server.world

import kotlin.math.floor

// 지형 생성용 Perlin 노이즈. client/src/noise.ts를 그대로 옮긴 것이다.
//
// 서버와 클라이언트가 같은 시드로 비트 단위까지 같은 지형을 만들어야 하므로,
// 계산 순서까지 TS와 똑같이 둔다. 부동소수점 덧셈·곱셈은 결합법칙이 성립하지 않아서
// a * b * c를 a * (b * c)로 바꾸기만 해도 마지막 비트가 달라질 수 있다.
// 둘이 같은 결과를 내는지는 TerrainGoldenTest가 확인한다.

// 32비트를 넘는 16진수 리터럴은 Kotlin에서 Long이 된다. toInt()로 하위 32비트만 남겨
// JS의 Math.imul이 인자를 ToInt32로 자르는 것과 같은 값을 만든다.
private const val MULBERRY_INCREMENT = 0x6d2b79f5
private const val HASH_X = 0x27d4eb2d
private const val HASH_Z = 0x165667b1
private const val HASH_SEED = 0x9e3779b9L.toInt()
private const val MURMUR_C1 = 0x85ebca6bL.toInt()
private const val MURMUR_C2 = 0xc2b2ae35L.toInt()
private const val CHANNEL_MIX = 0x632be5ab

// 2^32. 부호 없는 32비트 정수를 이 값으로 나누면 [0, 1)이 된다.
private const val TWO_POW_32 = 4294967296.0

private fun fade(t: Double): Double = t * t * t * (t * (t * 6 - 15) + 10)

private fun lerp(a: Double, b: Double, t: Double): Double = a + t * (b - a)

private fun grad2d(hash: Int, x: Double, y: Double): Double {
    val h = hash and 3
    val u = if (h < 2) x else -x
    val v = if (h == 0 || h == 3) y else -y
    return u + v
}

private fun grad3d(hash: Int, x: Double, y: Double, z: Double): Double {
    val h = hash and 15
    val u = if (h < 8) x else y
    val v = if (h < 4) y else if (h == 12 || h == 14) x else z
    return (if (h and 1 == 0) u else -u) + (if (h and 2 == 0) v else -v)
}

/**
 * Int의 32비트를 부호 없는 값으로 읽어 [0, 1)로 바꾼다 — JS의 `(h >>> 0) / 2^32`
 *
 * Kotlin Int는 항상 부호가 있어서 최상위 비트가 1이면 음수다. Long으로 넓힌 뒤
 * 하위 32비트만 남기면 0 ~ 2^32 - 1의 부호 없는 값이 된다.
 */
private fun unsignedUnit(h: Int): Double = (h.toLong() and 0xffffffffL).toDouble() / TWO_POW_32

/**
 * 시드 하나로 [0, 1) 난수를 차례로 뽑는 의사난수 생성기 (mulberry32)
 *
 * JS 코드의 `>>> 0`은 "부호 없는 32비트로 보라"는 뜻인데, 비트 자체는 바꾸지 않는다.
 * 그래서 Kotlin에서는 Int 그대로 계산하고, 마지막에 [0, 1)로 바꿀 때만 부호 없이 읽는다.
 * Int 덧셈·곱셈은 32비트로 넘치며 감싸지므로(wrap) JS의 `| 0`, Math.imul과 같은 비트가 나온다.
 */
private fun mulberry32(seed: Int): () -> Double {
    var state = seed
    return {
        state += MULBERRY_INCREMENT
        var t = state
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        unsignedUnit(t xor (t ushr 14))
    }
}

/**
 * 정수 좌표 (x, z)를 [0, 1) 범위의 의사난수로 바꾸는 함수
 *
 * JS의 `>>>`(부호 없는 오른쪽 시프트)는 Kotlin의 `ushr`이다. `shr`을 쓰면 음수일 때
 * 왼쪽이 1로 채워져 결과가 달라진다.
 */
fun hash2d(x: Int, z: Int, seed: Int = 0): Double {
    var h = (x * HASH_X) xor (z * HASH_Z) xor (seed * HASH_SEED)
    h = (h xor (h ushr 15)) * MURMUR_C1
    h = (h xor (h ushr 13)) * MURMUR_C2
    h = h xor (h ushr 16)
    return unsignedUnit(h)
}

/**
 * 월드 시드 하나로 만든 노이즈 묶음 — 한 월드의 지형은 모두 이 인스턴스에서 나온다
 *
 * 시드로 순열표를 섞는 것만으로 월드마다 다른 지형을 얻는다.
 */
class Noise(val seed: Int) {
    // 순열표를 두 번 이어 붙인 512칸. P[P[xi] + yi]처럼 더한 인덱스가 255를 넘어도 % 없이 읽을 수 있다.
    // TS는 Uint8Array지만 값이 0–255라 IntArray에 그대로 담는다 (Kotlin Byte는 부호가 있어 128 이상이 음수가 된다).
    private val p = IntArray(512)

    init {
        val perm = IntArray(256) { it }
        val random = mulberry32(seed)
        // Fisher–Yates 셔플
        for (i in 255 downTo 1) {
            val j = floor(random() * (i + 1)).toInt()
            val tmp = perm[i]
            perm[i] = perm[j]
            perm[j] = tmp
        }
        for (i in 0 until 256) {
            p[i] = perm[i]
            p[256 + i] = perm[i]
        }
    }

    fun noise2d(x: Double, y: Double): Double {
        val xi = cell(x)
        val yi = cell(y)
        val xf = x - floor(x)
        val yf = y - floor(y)

        val u = fade(xf)
        val v = fade(yf)

        val aa = p[p[xi] + yi]
        val ab = p[p[xi] + yi + 1]
        val ba = p[p[xi + 1] + yi]
        val bb = p[p[xi + 1] + yi + 1]

        return lerp(
            lerp(grad2d(aa, xf, yf), grad2d(ba, xf - 1, yf), u),
            lerp(grad2d(ab, xf, yf - 1), grad2d(bb, xf - 1, yf - 1), u),
            v,
        )
    }

    fun noise3d(x: Double, y: Double, z: Double): Double {
        val xi = cell(x)
        val yi = cell(y)
        val zi = cell(z)
        val xf = x - floor(x)
        val yf = y - floor(y)
        val zf = z - floor(z)

        val u = fade(xf)
        val v = fade(yf)
        val w = fade(zf)

        val aaa = p[p[p[xi] + yi] + zi]
        val aba = p[p[p[xi] + yi + 1] + zi]
        val aab = p[p[p[xi] + yi] + zi + 1]
        val abb = p[p[p[xi] + yi + 1] + zi + 1]
        val baa = p[p[p[xi + 1] + yi] + zi]
        val bba = p[p[p[xi + 1] + yi + 1] + zi]
        val bab = p[p[p[xi + 1] + yi] + zi + 1]
        val bbb = p[p[p[xi + 1] + yi + 1] + zi + 1]

        val x1 = lerp(grad3d(aaa, xf, yf, zf), grad3d(baa, xf - 1, yf, zf), u)
        val x2 = lerp(grad3d(aba, xf, yf - 1, zf), grad3d(bba, xf - 1, yf - 1, zf), u)
        val x3 = lerp(grad3d(aab, xf, yf, zf - 1), grad3d(bab, xf - 1, yf, zf - 1), u)
        val x4 = lerp(grad3d(abb, xf, yf - 1, zf - 1), grad3d(bbb, xf - 1, yf - 1, zf - 1), u)

        return lerp(lerp(x1, x2, v), lerp(x3, x4, v), w)
    }

    fun fbm(x: Double, y: Double, octaves: Int, lacunarity: Double, gain: Double): Double {
        var sum = 0.0
        var amp = 1.0
        var freq = 1.0
        var max = 0.0
        for (i in 0 until octaves) {
            sum += noise2d(x * freq, y * freq) * amp
            max += amp
            amp *= gain
            freq *= lacunarity
        }
        return sum / max
    }

    /**
     * 이 월드에서 정수 좌표 (x, z)의 [0, 1) 의사난수를 뽑는 함수
     * @param channel 같은 좌표에서 서로 독립적인 값을 여러 개 뽑기 위한 번호
     */
    // 이름만 쓰면 이 멤버 함수 자신이 불려 무한 재귀가 된다 (클래스 안에서는 멤버가 최상위 함수보다 우선).
    // 그래서 최상위 hash2d를 패키지 경로로 부른다.
    fun hash2d(x: Int, z: Int, channel: Int): Double =
        dev.viw.server.world.hash2d(x, z, seed xor (channel * CHANNEL_MIX))

    /**
     * 좌표가 속한 격자 칸 번호의 하위 8비트 — JS의 `Math.floor(x) & 255`
     *
     * 음수도 2의 보수 비트에 `and 255`를 하므로 0–255가 나온다 (floor(-0.5) = -1 → 255).
     * 단 Double → Int 변환은 Int 범위를 넘으면 JS(2^32로 감쌈)와 Kotlin(최댓값에서 멈춤)이 달라진다.
     * 노이즈 좌표는 월드 좌표에 0.01 같은 배율을 곱한 값이라 이 범위에 닿지 않는다.
     */
    private fun cell(v: Double): Int = floor(v).toInt() and 255
}
