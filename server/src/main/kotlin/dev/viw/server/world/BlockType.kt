package dev.viw.server.world

/**
 * 블록 종류 번호. client/src/block.ts의 BlockType과 값이 같아야 한다
 *
 * 청크 블록 배열(1칸 = 1바이트)에 이 값이 그대로 들어가고, 그 바이트가 클라이언트로 전송·저장된다.
 * enum class 대신 Byte 상수로 둔 이유도 그것이다 — 배열에 넣고 꺼낼 때 변환이 필요 없다.
 * TS의 const enum이 컴파일 시 숫자로 바뀌는 것과 같은 모양이다.
 */
object BlockType {
    const val AIR: Byte = 0
    const val GRASS: Byte = 1
    const val DIRT: Byte = 2
    const val STONE: Byte = 3
    const val SAND: Byte = 4
    const val WOOD: Byte = 5
    const val LEAVES: Byte = 6
    const val SNOW: Byte = 7

    /** 이 바이트가 정의된 블록 번호인지. 클라이언트가 보낸 값을 월드에 넣기 전에 확인한다. */
    fun isValid(type: Byte): Boolean = type in AIR..SNOW
}
