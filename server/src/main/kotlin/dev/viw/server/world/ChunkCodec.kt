package dev.viw.server.world

/**
 * 청크 바이트 포맷의 버전. client/src/chunkCodec.ts의 CHUNK_FORMAT_VERSION과 같아야 한다
 *
 * 서버가 보낸 청크 바이트를 클라이언트가 decodeChunk로 그대로 읽는다.
 * 저장(#31)도 같은 포맷을 쓴다.
 */
const val CHUNK_FORMAT_VERSION: Byte = 1

// [0]: 포맷 버전, [1..]: 블록 배열 (Chunk.blocks와 같은 순서)
private const val HEADER_SIZE = 1

/**
 * 청크 블록 배열을 전송·저장용 바이트로 바꾸는 함수
 *
 * 항상 새 배열에 복사한다. 이 바이트가 전송 대기열에 머무는 동안 월드가 같은 청크를 또 바꿔도,
 * 보내지는 내용은 이 함수를 부른 순간의 상태로 고정된다.
 */
fun encodeChunk(blocks: ByteArray): ByteArray {
    val bytes = ByteArray(HEADER_SIZE + blocks.size)
    bytes[0] = CHUNK_FORMAT_VERSION
    blocks.copyInto(bytes, destinationOffset = HEADER_SIZE)
    return bytes
}
