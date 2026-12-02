package co.dbdigital.alfred.lists

import java.security.SecureRandom
import java.util.UUID

private val random = SecureRandom()

/**
 * A UUIDv7 (RFC 9562): 48-bit Unix-ms timestamp, version 7, then random bits with the
 * RFC variant. `java.util.UUID` only makes v4, and the server checks UUID syntax.
 */
fun uuidV7(nowMs: Long = System.currentTimeMillis()): String {
    val randA = random.nextInt() and 0x0FFF
    val randB = random.nextLong()
    val msb = ((nowMs and 0xFFFF_FFFF_FFFFL) shl 16) or (0x7L shl 12) or randA.toLong()
    val lsb = (randB and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE // variant 0b10
    return UUID(msb, lsb).toString()
}
