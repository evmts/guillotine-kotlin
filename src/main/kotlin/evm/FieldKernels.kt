package evm

import java.math.BigInteger

// Generated limb kernels (scripts are not needed at build time). Each product
// column accumulates in one Long: nine 29-bit limbs give at most 18 products
// below 2^58 per column, fourteen 28-bit limbs at most 28 below 2^56.
private const val MASK28 = (1L shl 28) - 1
private const val MASK29 = (1L shl 29) - 1

/** Generic Montgomery field of at most 261 bits. */
internal open class Fp9(modulus: BigInteger) : Fp(modulus, 29) {
    override fun mul(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]
        val b0 = m[b + 0]; val b1 = m[b + 1]; val b2 = m[b + 2]; val b3 = m[b + 3]; val b4 = m[b + 4]; val b5 = m[b + 5]; val b6 = m[b + 6]; val b7 = m[b + 7]; val b8 = m[b + 8]
        val p = this.p
        val p0 = p[0]; val p1 = p[1]; val p2 = p[2]; val p3 = p[3]; val p4 = p[4]; val p5 = p[5]; val p6 = p[6]; val p7 = p[7]; val p8 = p[8]
        val k = this.k
        var acc = 0L
        acc += a0 * b0
        val q0 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q0 * p0) ushr 29
        acc += a0 * b1 + a1 * b0 + q0 * p1
        val q1 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q1 * p0) ushr 29
        acc += a0 * b2 + a1 * b1 + a2 * b0 + q0 * p2 + q1 * p1
        val q2 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q2 * p0) ushr 29
        acc += a0 * b3 + a1 * b2 + a2 * b1 + a3 * b0 + q0 * p3 + q1 * p2 + q2 * p1
        val q3 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q3 * p0) ushr 29
        acc += a0 * b4 + a1 * b3 + a2 * b2 + a3 * b1 + a4 * b0 + q0 * p4 + q1 * p3 + q2 * p2 + q3 * p1
        val q4 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q4 * p0) ushr 29
        acc += a0 * b5 + a1 * b4 + a2 * b3 + a3 * b2 + a4 * b1 + a5 * b0 + q0 * p5 + q1 * p4 + q2 * p3 + q3 * p2 + q4 * p1
        val q5 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q5 * p0) ushr 29
        acc += a0 * b6 + a1 * b5 + a2 * b4 + a3 * b3 + a4 * b2 + a5 * b1 + a6 * b0 + q0 * p6 + q1 * p5 + q2 * p4 + q3 * p3 + q4 * p2 + q5 * p1
        val q6 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q6 * p0) ushr 29
        acc += a0 * b7 + a1 * b6 + a2 * b5 + a3 * b4 + a4 * b3 + a5 * b2 + a6 * b1 + a7 * b0 + q0 * p7 + q1 * p6 + q2 * p5 + q3 * p4 + q4 * p3 + q5 * p2 + q6 * p1
        val q7 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q7 * p0) ushr 29
        acc += a0 * b8 + a1 * b7 + a2 * b6 + a3 * b5 + a4 * b4 + a5 * b3 + a6 * b2 + a7 * b1 + a8 * b0 + q0 * p8 + q1 * p7 + q2 * p6 + q3 * p5 + q4 * p4 + q5 * p3 + q6 * p2 + q7 * p1
        val q8 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q8 * p0) ushr 29
        acc += a1 * b8 + a2 * b7 + a3 * b6 + a4 * b5 + a5 * b4 + a6 * b3 + a7 * b2 + a8 * b1 + q1 * p8 + q2 * p7 + q3 * p6 + q4 * p5 + q5 * p4 + q6 * p3 + q7 * p2 + q8 * p1
        val t0 = acc and MASK29
        acc = acc ushr 29
        acc += a2 * b8 + a3 * b7 + a4 * b6 + a5 * b5 + a6 * b4 + a7 * b3 + a8 * b2 + q2 * p8 + q3 * p7 + q4 * p6 + q5 * p5 + q6 * p4 + q7 * p3 + q8 * p2
        val t1 = acc and MASK29
        acc = acc ushr 29
        acc += a3 * b8 + a4 * b7 + a5 * b6 + a6 * b5 + a7 * b4 + a8 * b3 + q3 * p8 + q4 * p7 + q5 * p6 + q6 * p5 + q7 * p4 + q8 * p3
        val t2 = acc and MASK29
        acc = acc ushr 29
        acc += a4 * b8 + a5 * b7 + a6 * b6 + a7 * b5 + a8 * b4 + q4 * p8 + q5 * p7 + q6 * p6 + q7 * p5 + q8 * p4
        val t3 = acc and MASK29
        acc = acc ushr 29
        acc += a5 * b8 + a6 * b7 + a7 * b6 + a8 * b5 + q5 * p8 + q6 * p7 + q7 * p6 + q8 * p5
        val t4 = acc and MASK29
        acc = acc ushr 29
        acc += a6 * b8 + a7 * b7 + a8 * b6 + q6 * p8 + q7 * p7 + q8 * p6
        val t5 = acc and MASK29
        acc = acc ushr 29
        acc += a7 * b8 + a8 * b7 + q7 * p8 + q8 * p7
        val t6 = acc and MASK29
        acc = acc ushr 29
        acc += a8 * b8 + q8 * p8
        val t7 = acc and MASK29
        acc = acc ushr 29
        val t8 = acc
        var y = t0 - p0; val d0 = y and MASK29
        y = t1 - p1 + (y shr 63); val d1 = y and MASK29
        y = t2 - p2 + (y shr 63); val d2 = y and MASK29
        y = t3 - p3 + (y shr 63); val d3 = y and MASK29
        y = t4 - p4 + (y shr 63); val d4 = y and MASK29
        y = t5 - p5 + (y shr 63); val d5 = y and MASK29
        y = t6 - p6 + (y shr 63); val d6 = y and MASK29
        y = t7 - p7 + (y shr 63); val d7 = y and MASK29
        y = t8 - p8 + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8
        }
    }

    override fun sqr(s: Arena, r: Int, a: Int) {
        val m = s.m
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]
        val p = this.p
        val p0 = p[0]; val p1 = p[1]; val p2 = p[2]; val p3 = p[3]; val p4 = p[4]; val p5 = p[5]; val p6 = p[6]; val p7 = p[7]; val p8 = p[8]
        val k = this.k
        var acc = 0L
        acc += a0 * a0
        val q0 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q0 * p0) ushr 29
        acc += ((a0 * a1) shl 1) + q0 * p1
        val q1 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q1 * p0) ushr 29
        acc += ((a0 * a2) shl 1) + a1 * a1 + q0 * p2 + q1 * p1
        val q2 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q2 * p0) ushr 29
        acc += ((a0 * a3 + a1 * a2) shl 1) + q0 * p3 + q1 * p2 + q2 * p1
        val q3 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q3 * p0) ushr 29
        acc += ((a0 * a4 + a1 * a3) shl 1) + a2 * a2 + q0 * p4 + q1 * p3 + q2 * p2 + q3 * p1
        val q4 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q4 * p0) ushr 29
        acc += ((a0 * a5 + a1 * a4 + a2 * a3) shl 1) + q0 * p5 + q1 * p4 + q2 * p3 + q3 * p2 + q4 * p1
        val q5 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q5 * p0) ushr 29
        acc += ((a0 * a6 + a1 * a5 + a2 * a4) shl 1) + a3 * a3 + q0 * p6 + q1 * p5 + q2 * p4 + q3 * p3 + q4 * p2 + q5 * p1
        val q6 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q6 * p0) ushr 29
        acc += ((a0 * a7 + a1 * a6 + a2 * a5 + a3 * a4) shl 1) + q0 * p7 + q1 * p6 + q2 * p5 + q3 * p4 + q4 * p3 + q5 * p2 + q6 * p1
        val q7 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q7 * p0) ushr 29
        acc += ((a0 * a8 + a1 * a7 + a2 * a6 + a3 * a5) shl 1) + a4 * a4 + q0 * p8 + q1 * p7 + q2 * p6 + q3 * p5 + q4 * p4 + q5 * p3 + q6 * p2 + q7 * p1
        val q8 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q8 * p0) ushr 29
        acc += ((a1 * a8 + a2 * a7 + a3 * a6 + a4 * a5) shl 1) + q1 * p8 + q2 * p7 + q3 * p6 + q4 * p5 + q5 * p4 + q6 * p3 + q7 * p2 + q8 * p1
        val t0 = acc and MASK29
        acc = acc ushr 29
        acc += ((a2 * a8 + a3 * a7 + a4 * a6) shl 1) + a5 * a5 + q2 * p8 + q3 * p7 + q4 * p6 + q5 * p5 + q6 * p4 + q7 * p3 + q8 * p2
        val t1 = acc and MASK29
        acc = acc ushr 29
        acc += ((a3 * a8 + a4 * a7 + a5 * a6) shl 1) + q3 * p8 + q4 * p7 + q5 * p6 + q6 * p5 + q7 * p4 + q8 * p3
        val t2 = acc and MASK29
        acc = acc ushr 29
        acc += ((a4 * a8 + a5 * a7) shl 1) + a6 * a6 + q4 * p8 + q5 * p7 + q6 * p6 + q7 * p5 + q8 * p4
        val t3 = acc and MASK29
        acc = acc ushr 29
        acc += ((a5 * a8 + a6 * a7) shl 1) + q5 * p8 + q6 * p7 + q7 * p6 + q8 * p5
        val t4 = acc and MASK29
        acc = acc ushr 29
        acc += ((a6 * a8) shl 1) + a7 * a7 + q6 * p8 + q7 * p7 + q8 * p6
        val t5 = acc and MASK29
        acc = acc ushr 29
        acc += ((a7 * a8) shl 1) + q7 * p8 + q8 * p7
        val t6 = acc and MASK29
        acc = acc ushr 29
        acc += a8 * a8 + q8 * p8
        val t7 = acc and MASK29
        acc = acc ushr 29
        val t8 = acc
        var y = t0 - p0; val d0 = y and MASK29
        y = t1 - p1 + (y shr 63); val d1 = y and MASK29
        y = t2 - p2 + (y shr 63); val d2 = y and MASK29
        y = t3 - p3 + (y shr 63); val d3 = y and MASK29
        y = t4 - p4 + (y shr 63); val d4 = y and MASK29
        y = t5 - p5 + (y shr 63); val d5 = y and MASK29
        y = t6 - p6 + (y shr 63); val d6 = y and MASK29
        y = t7 - p7 + (y shr 63); val d7 = y and MASK29
        y = t8 - p8 + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8
        }
    }

    override fun add(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        val p = this.p
        var x = m[a] + m[b]; val s0 = x and MASK29
        x = (x ushr 29) + m[a + 1] + m[b + 1]; val s1 = x and MASK29
        x = (x ushr 29) + m[a + 2] + m[b + 2]; val s2 = x and MASK29
        x = (x ushr 29) + m[a + 3] + m[b + 3]; val s3 = x and MASK29
        x = (x ushr 29) + m[a + 4] + m[b + 4]; val s4 = x and MASK29
        x = (x ushr 29) + m[a + 5] + m[b + 5]; val s5 = x and MASK29
        x = (x ushr 29) + m[a + 6] + m[b + 6]; val s6 = x and MASK29
        x = (x ushr 29) + m[a + 7] + m[b + 7]; val s7 = x and MASK29
        val s8 = (x ushr 29) + m[a + 8] + m[b + 8]
        var y = s0 - p[0]; val d0 = y and MASK29
        y = s1 - p[1] + (y shr 63); val d1 = y and MASK29
        y = s2 - p[2] + (y shr 63); val d2 = y and MASK29
        y = s3 - p[3] + (y shr 63); val d3 = y and MASK29
        y = s4 - p[4] + (y shr 63); val d4 = y and MASK29
        y = s5 - p[5] + (y shr 63); val d5 = y and MASK29
        y = s6 - p[6] + (y shr 63); val d6 = y and MASK29
        y = s7 - p[7] + (y shr 63); val d7 = y and MASK29
        y = s8 - p[8] + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = s0; m[r + 1] = s1; m[r + 2] = s2; m[r + 3] = s3; m[r + 4] = s4; m[r + 5] = s5; m[r + 6] = s6; m[r + 7] = s7; m[r + 8] = s8
        }
    }

    override fun sub(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        var x = m[a] - m[b]; val d0 = x and MASK29
        x = m[a + 1] - m[b + 1] + (x shr 63); val d1 = x and MASK29
        x = m[a + 2] - m[b + 2] + (x shr 63); val d2 = x and MASK29
        x = m[a + 3] - m[b + 3] + (x shr 63); val d3 = x and MASK29
        x = m[a + 4] - m[b + 4] + (x shr 63); val d4 = x and MASK29
        x = m[a + 5] - m[b + 5] + (x shr 63); val d5 = x and MASK29
        x = m[a + 6] - m[b + 6] + (x shr 63); val d6 = x and MASK29
        x = m[a + 7] - m[b + 7] + (x shr 63); val d7 = x and MASK29
        x = m[a + 8] - m[b + 8] + (x shr 63); val d8 = x and MASK29
        if (x < 0) {
            val p = this.p
            var y = d0 + p[0]; m[r] = y and MASK29
            y = (y ushr 29) + d1 + p[1]; m[r + 1] = y and MASK29
            y = (y ushr 29) + d2 + p[2]; m[r + 2] = y and MASK29
            y = (y ushr 29) + d3 + p[3]; m[r + 3] = y and MASK29
            y = (y ushr 29) + d4 + p[4]; m[r + 4] = y and MASK29
            y = (y ushr 29) + d5 + p[5]; m[r + 5] = y and MASK29
            y = (y ushr 29) + d6 + p[6]; m[r + 6] = y and MASK29
            y = (y ushr 29) + d7 + p[7]; m[r + 7] = y and MASK29
            y = (y ushr 29) + d8 + p[8]; m[r + 8] = y and MASK29
        } else {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8
        }
    }
}

/** Generic Montgomery field of at most 392 bits. */
internal class Fp14(modulus: BigInteger) : Fp(modulus, 28) {
    override fun mul(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]; val a9 = m[a + 9]; val a10 = m[a + 10]; val a11 = m[a + 11]; val a12 = m[a + 12]; val a13 = m[a + 13]
        val b0 = m[b + 0]; val b1 = m[b + 1]; val b2 = m[b + 2]; val b3 = m[b + 3]; val b4 = m[b + 4]; val b5 = m[b + 5]; val b6 = m[b + 6]; val b7 = m[b + 7]; val b8 = m[b + 8]; val b9 = m[b + 9]; val b10 = m[b + 10]; val b11 = m[b + 11]; val b12 = m[b + 12]; val b13 = m[b + 13]
        val p = this.p
        val p0 = p[0]; val p1 = p[1]; val p2 = p[2]; val p3 = p[3]; val p4 = p[4]; val p5 = p[5]; val p6 = p[6]; val p7 = p[7]; val p8 = p[8]; val p9 = p[9]; val p10 = p[10]; val p11 = p[11]; val p12 = p[12]; val p13 = p[13]
        val k = this.k
        var acc = 0L
        acc += a0 * b0
        val q0 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q0 * p0) ushr 28
        acc += a0 * b1 + a1 * b0 + q0 * p1
        val q1 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q1 * p0) ushr 28
        acc += a0 * b2 + a1 * b1 + a2 * b0 + q0 * p2 + q1 * p1
        val q2 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q2 * p0) ushr 28
        acc += a0 * b3 + a1 * b2 + a2 * b1 + a3 * b0 + q0 * p3 + q1 * p2 + q2 * p1
        val q3 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q3 * p0) ushr 28
        acc += a0 * b4 + a1 * b3 + a2 * b2 + a3 * b1 + a4 * b0 + q0 * p4 + q1 * p3 + q2 * p2 + q3 * p1
        val q4 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q4 * p0) ushr 28
        acc += a0 * b5 + a1 * b4 + a2 * b3 + a3 * b2 + a4 * b1 + a5 * b0 + q0 * p5 + q1 * p4 + q2 * p3 + q3 * p2 + q4 * p1
        val q5 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q5 * p0) ushr 28
        acc += a0 * b6 + a1 * b5 + a2 * b4 + a3 * b3 + a4 * b2 + a5 * b1 + a6 * b0 + q0 * p6 + q1 * p5 + q2 * p4 + q3 * p3 + q4 * p2 + q5 * p1
        val q6 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q6 * p0) ushr 28
        acc += a0 * b7 + a1 * b6 + a2 * b5 + a3 * b4 + a4 * b3 + a5 * b2 + a6 * b1 + a7 * b0 + q0 * p7 + q1 * p6 + q2 * p5 + q3 * p4 + q4 * p3 + q5 * p2 + q6 * p1
        val q7 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q7 * p0) ushr 28
        acc += a0 * b8 + a1 * b7 + a2 * b6 + a3 * b5 + a4 * b4 + a5 * b3 + a6 * b2 + a7 * b1 + a8 * b0 + q0 * p8 + q1 * p7 + q2 * p6 + q3 * p5 + q4 * p4 + q5 * p3 + q6 * p2 + q7 * p1
        val q8 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q8 * p0) ushr 28
        acc += a0 * b9 + a1 * b8 + a2 * b7 + a3 * b6 + a4 * b5 + a5 * b4 + a6 * b3 + a7 * b2 + a8 * b1 + a9 * b0 + q0 * p9 + q1 * p8 + q2 * p7 + q3 * p6 + q4 * p5 + q5 * p4 + q6 * p3 + q7 * p2 + q8 * p1
        val q9 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q9 * p0) ushr 28
        acc += a0 * b10 + a1 * b9 + a2 * b8 + a3 * b7 + a4 * b6 + a5 * b5 + a6 * b4 + a7 * b3 + a8 * b2 + a9 * b1 + a10 * b0 + q0 * p10 + q1 * p9 + q2 * p8 + q3 * p7 + q4 * p6 + q5 * p5 + q6 * p4 + q7 * p3 + q8 * p2 + q9 * p1
        val q10 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q10 * p0) ushr 28
        acc += a0 * b11 + a1 * b10 + a2 * b9 + a3 * b8 + a4 * b7 + a5 * b6 + a6 * b5 + a7 * b4 + a8 * b3 + a9 * b2 + a10 * b1 + a11 * b0 + q0 * p11 + q1 * p10 + q2 * p9 + q3 * p8 + q4 * p7 + q5 * p6 + q6 * p5 + q7 * p4 + q8 * p3 + q9 * p2 + q10 * p1
        val q11 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q11 * p0) ushr 28
        acc += a0 * b12 + a1 * b11 + a2 * b10 + a3 * b9 + a4 * b8 + a5 * b7 + a6 * b6 + a7 * b5 + a8 * b4 + a9 * b3 + a10 * b2 + a11 * b1 + a12 * b0 + q0 * p12 + q1 * p11 + q2 * p10 + q3 * p9 + q4 * p8 + q5 * p7 + q6 * p6 + q7 * p5 + q8 * p4 + q9 * p3 + q10 * p2 + q11 * p1
        val q12 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q12 * p0) ushr 28
        acc += a0 * b13 + a1 * b12 + a2 * b11 + a3 * b10 + a4 * b9 + a5 * b8 + a6 * b7 + a7 * b6 + a8 * b5 + a9 * b4 + a10 * b3 + a11 * b2 + a12 * b1 + a13 * b0 + q0 * p13 + q1 * p12 + q2 * p11 + q3 * p10 + q4 * p9 + q5 * p8 + q6 * p7 + q7 * p6 + q8 * p5 + q9 * p4 + q10 * p3 + q11 * p2 + q12 * p1
        val q13 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q13 * p0) ushr 28
        acc += a1 * b13 + a2 * b12 + a3 * b11 + a4 * b10 + a5 * b9 + a6 * b8 + a7 * b7 + a8 * b6 + a9 * b5 + a10 * b4 + a11 * b3 + a12 * b2 + a13 * b1 + q1 * p13 + q2 * p12 + q3 * p11 + q4 * p10 + q5 * p9 + q6 * p8 + q7 * p7 + q8 * p6 + q9 * p5 + q10 * p4 + q11 * p3 + q12 * p2 + q13 * p1
        val t0 = acc and MASK28
        acc = acc ushr 28
        acc += a2 * b13 + a3 * b12 + a4 * b11 + a5 * b10 + a6 * b9 + a7 * b8 + a8 * b7 + a9 * b6 + a10 * b5 + a11 * b4 + a12 * b3 + a13 * b2 + q2 * p13 + q3 * p12 + q4 * p11 + q5 * p10 + q6 * p9 + q7 * p8 + q8 * p7 + q9 * p6 + q10 * p5 + q11 * p4 + q12 * p3 + q13 * p2
        val t1 = acc and MASK28
        acc = acc ushr 28
        acc += a3 * b13 + a4 * b12 + a5 * b11 + a6 * b10 + a7 * b9 + a8 * b8 + a9 * b7 + a10 * b6 + a11 * b5 + a12 * b4 + a13 * b3 + q3 * p13 + q4 * p12 + q5 * p11 + q6 * p10 + q7 * p9 + q8 * p8 + q9 * p7 + q10 * p6 + q11 * p5 + q12 * p4 + q13 * p3
        val t2 = acc and MASK28
        acc = acc ushr 28
        acc += a4 * b13 + a5 * b12 + a6 * b11 + a7 * b10 + a8 * b9 + a9 * b8 + a10 * b7 + a11 * b6 + a12 * b5 + a13 * b4 + q4 * p13 + q5 * p12 + q6 * p11 + q7 * p10 + q8 * p9 + q9 * p8 + q10 * p7 + q11 * p6 + q12 * p5 + q13 * p4
        val t3 = acc and MASK28
        acc = acc ushr 28
        acc += a5 * b13 + a6 * b12 + a7 * b11 + a8 * b10 + a9 * b9 + a10 * b8 + a11 * b7 + a12 * b6 + a13 * b5 + q5 * p13 + q6 * p12 + q7 * p11 + q8 * p10 + q9 * p9 + q10 * p8 + q11 * p7 + q12 * p6 + q13 * p5
        val t4 = acc and MASK28
        acc = acc ushr 28
        acc += a6 * b13 + a7 * b12 + a8 * b11 + a9 * b10 + a10 * b9 + a11 * b8 + a12 * b7 + a13 * b6 + q6 * p13 + q7 * p12 + q8 * p11 + q9 * p10 + q10 * p9 + q11 * p8 + q12 * p7 + q13 * p6
        val t5 = acc and MASK28
        acc = acc ushr 28
        acc += a7 * b13 + a8 * b12 + a9 * b11 + a10 * b10 + a11 * b9 + a12 * b8 + a13 * b7 + q7 * p13 + q8 * p12 + q9 * p11 + q10 * p10 + q11 * p9 + q12 * p8 + q13 * p7
        val t6 = acc and MASK28
        acc = acc ushr 28
        acc += a8 * b13 + a9 * b12 + a10 * b11 + a11 * b10 + a12 * b9 + a13 * b8 + q8 * p13 + q9 * p12 + q10 * p11 + q11 * p10 + q12 * p9 + q13 * p8
        val t7 = acc and MASK28
        acc = acc ushr 28
        acc += a9 * b13 + a10 * b12 + a11 * b11 + a12 * b10 + a13 * b9 + q9 * p13 + q10 * p12 + q11 * p11 + q12 * p10 + q13 * p9
        val t8 = acc and MASK28
        acc = acc ushr 28
        acc += a10 * b13 + a11 * b12 + a12 * b11 + a13 * b10 + q10 * p13 + q11 * p12 + q12 * p11 + q13 * p10
        val t9 = acc and MASK28
        acc = acc ushr 28
        acc += a11 * b13 + a12 * b12 + a13 * b11 + q11 * p13 + q12 * p12 + q13 * p11
        val t10 = acc and MASK28
        acc = acc ushr 28
        acc += a12 * b13 + a13 * b12 + q12 * p13 + q13 * p12
        val t11 = acc and MASK28
        acc = acc ushr 28
        acc += a13 * b13 + q13 * p13
        val t12 = acc and MASK28
        acc = acc ushr 28
        val t13 = acc
        var y = t0 - p0; val d0 = y and MASK28
        y = t1 - p1 + (y shr 63); val d1 = y and MASK28
        y = t2 - p2 + (y shr 63); val d2 = y and MASK28
        y = t3 - p3 + (y shr 63); val d3 = y and MASK28
        y = t4 - p4 + (y shr 63); val d4 = y and MASK28
        y = t5 - p5 + (y shr 63); val d5 = y and MASK28
        y = t6 - p6 + (y shr 63); val d6 = y and MASK28
        y = t7 - p7 + (y shr 63); val d7 = y and MASK28
        y = t8 - p8 + (y shr 63); val d8 = y and MASK28
        y = t9 - p9 + (y shr 63); val d9 = y and MASK28
        y = t10 - p10 + (y shr 63); val d10 = y and MASK28
        y = t11 - p11 + (y shr 63); val d11 = y and MASK28
        y = t12 - p12 + (y shr 63); val d12 = y and MASK28
        y = t13 - p13 + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8; m[r + 9] = d9; m[r + 10] = d10; m[r + 11] = d11; m[r + 12] = d12; m[r + 13] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8; m[r + 9] = t9; m[r + 10] = t10; m[r + 11] = t11; m[r + 12] = t12; m[r + 13] = t13
        }
    }

    override fun sqr(s: Arena, r: Int, a: Int) {
        val m = s.m
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]; val a9 = m[a + 9]; val a10 = m[a + 10]; val a11 = m[a + 11]; val a12 = m[a + 12]; val a13 = m[a + 13]
        val p = this.p
        val p0 = p[0]; val p1 = p[1]; val p2 = p[2]; val p3 = p[3]; val p4 = p[4]; val p5 = p[5]; val p6 = p[6]; val p7 = p[7]; val p8 = p[8]; val p9 = p[9]; val p10 = p[10]; val p11 = p[11]; val p12 = p[12]; val p13 = p[13]
        val k = this.k
        var acc = 0L
        acc += a0 * a0
        val q0 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q0 * p0) ushr 28
        acc += ((a0 * a1) shl 1) + q0 * p1
        val q1 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q1 * p0) ushr 28
        acc += ((a0 * a2) shl 1) + a1 * a1 + q0 * p2 + q1 * p1
        val q2 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q2 * p0) ushr 28
        acc += ((a0 * a3 + a1 * a2) shl 1) + q0 * p3 + q1 * p2 + q2 * p1
        val q3 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q3 * p0) ushr 28
        acc += ((a0 * a4 + a1 * a3) shl 1) + a2 * a2 + q0 * p4 + q1 * p3 + q2 * p2 + q3 * p1
        val q4 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q4 * p0) ushr 28
        acc += ((a0 * a5 + a1 * a4 + a2 * a3) shl 1) + q0 * p5 + q1 * p4 + q2 * p3 + q3 * p2 + q4 * p1
        val q5 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q5 * p0) ushr 28
        acc += ((a0 * a6 + a1 * a5 + a2 * a4) shl 1) + a3 * a3 + q0 * p6 + q1 * p5 + q2 * p4 + q3 * p3 + q4 * p2 + q5 * p1
        val q6 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q6 * p0) ushr 28
        acc += ((a0 * a7 + a1 * a6 + a2 * a5 + a3 * a4) shl 1) + q0 * p7 + q1 * p6 + q2 * p5 + q3 * p4 + q4 * p3 + q5 * p2 + q6 * p1
        val q7 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q7 * p0) ushr 28
        acc += ((a0 * a8 + a1 * a7 + a2 * a6 + a3 * a5) shl 1) + a4 * a4 + q0 * p8 + q1 * p7 + q2 * p6 + q3 * p5 + q4 * p4 + q5 * p3 + q6 * p2 + q7 * p1
        val q8 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q8 * p0) ushr 28
        acc += ((a0 * a9 + a1 * a8 + a2 * a7 + a3 * a6 + a4 * a5) shl 1) + q0 * p9 + q1 * p8 + q2 * p7 + q3 * p6 + q4 * p5 + q5 * p4 + q6 * p3 + q7 * p2 + q8 * p1
        val q9 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q9 * p0) ushr 28
        acc += ((a0 * a10 + a1 * a9 + a2 * a8 + a3 * a7 + a4 * a6) shl 1) + a5 * a5 + q0 * p10 + q1 * p9 + q2 * p8 + q3 * p7 + q4 * p6 + q5 * p5 + q6 * p4 + q7 * p3 + q8 * p2 + q9 * p1
        val q10 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q10 * p0) ushr 28
        acc += ((a0 * a11 + a1 * a10 + a2 * a9 + a3 * a8 + a4 * a7 + a5 * a6) shl 1) + q0 * p11 + q1 * p10 + q2 * p9 + q3 * p8 + q4 * p7 + q5 * p6 + q6 * p5 + q7 * p4 + q8 * p3 + q9 * p2 + q10 * p1
        val q11 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q11 * p0) ushr 28
        acc += ((a0 * a12 + a1 * a11 + a2 * a10 + a3 * a9 + a4 * a8 + a5 * a7) shl 1) + a6 * a6 + q0 * p12 + q1 * p11 + q2 * p10 + q3 * p9 + q4 * p8 + q5 * p7 + q6 * p6 + q7 * p5 + q8 * p4 + q9 * p3 + q10 * p2 + q11 * p1
        val q12 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q12 * p0) ushr 28
        acc += ((a0 * a13 + a1 * a12 + a2 * a11 + a3 * a10 + a4 * a9 + a5 * a8 + a6 * a7) shl 1) + q0 * p13 + q1 * p12 + q2 * p11 + q3 * p10 + q4 * p9 + q5 * p8 + q6 * p7 + q7 * p6 + q8 * p5 + q9 * p4 + q10 * p3 + q11 * p2 + q12 * p1
        val q13 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q13 * p0) ushr 28
        acc += ((a1 * a13 + a2 * a12 + a3 * a11 + a4 * a10 + a5 * a9 + a6 * a8) shl 1) + a7 * a7 + q1 * p13 + q2 * p12 + q3 * p11 + q4 * p10 + q5 * p9 + q6 * p8 + q7 * p7 + q8 * p6 + q9 * p5 + q10 * p4 + q11 * p3 + q12 * p2 + q13 * p1
        val t0 = acc and MASK28
        acc = acc ushr 28
        acc += ((a2 * a13 + a3 * a12 + a4 * a11 + a5 * a10 + a6 * a9 + a7 * a8) shl 1) + q2 * p13 + q3 * p12 + q4 * p11 + q5 * p10 + q6 * p9 + q7 * p8 + q8 * p7 + q9 * p6 + q10 * p5 + q11 * p4 + q12 * p3 + q13 * p2
        val t1 = acc and MASK28
        acc = acc ushr 28
        acc += ((a3 * a13 + a4 * a12 + a5 * a11 + a6 * a10 + a7 * a9) shl 1) + a8 * a8 + q3 * p13 + q4 * p12 + q5 * p11 + q6 * p10 + q7 * p9 + q8 * p8 + q9 * p7 + q10 * p6 + q11 * p5 + q12 * p4 + q13 * p3
        val t2 = acc and MASK28
        acc = acc ushr 28
        acc += ((a4 * a13 + a5 * a12 + a6 * a11 + a7 * a10 + a8 * a9) shl 1) + q4 * p13 + q5 * p12 + q6 * p11 + q7 * p10 + q8 * p9 + q9 * p8 + q10 * p7 + q11 * p6 + q12 * p5 + q13 * p4
        val t3 = acc and MASK28
        acc = acc ushr 28
        acc += ((a5 * a13 + a6 * a12 + a7 * a11 + a8 * a10) shl 1) + a9 * a9 + q5 * p13 + q6 * p12 + q7 * p11 + q8 * p10 + q9 * p9 + q10 * p8 + q11 * p7 + q12 * p6 + q13 * p5
        val t4 = acc and MASK28
        acc = acc ushr 28
        acc += ((a6 * a13 + a7 * a12 + a8 * a11 + a9 * a10) shl 1) + q6 * p13 + q7 * p12 + q8 * p11 + q9 * p10 + q10 * p9 + q11 * p8 + q12 * p7 + q13 * p6
        val t5 = acc and MASK28
        acc = acc ushr 28
        acc += ((a7 * a13 + a8 * a12 + a9 * a11) shl 1) + a10 * a10 + q7 * p13 + q8 * p12 + q9 * p11 + q10 * p10 + q11 * p9 + q12 * p8 + q13 * p7
        val t6 = acc and MASK28
        acc = acc ushr 28
        acc += ((a8 * a13 + a9 * a12 + a10 * a11) shl 1) + q8 * p13 + q9 * p12 + q10 * p11 + q11 * p10 + q12 * p9 + q13 * p8
        val t7 = acc and MASK28
        acc = acc ushr 28
        acc += ((a9 * a13 + a10 * a12) shl 1) + a11 * a11 + q9 * p13 + q10 * p12 + q11 * p11 + q12 * p10 + q13 * p9
        val t8 = acc and MASK28
        acc = acc ushr 28
        acc += ((a10 * a13 + a11 * a12) shl 1) + q10 * p13 + q11 * p12 + q12 * p11 + q13 * p10
        val t9 = acc and MASK28
        acc = acc ushr 28
        acc += ((a11 * a13) shl 1) + a12 * a12 + q11 * p13 + q12 * p12 + q13 * p11
        val t10 = acc and MASK28
        acc = acc ushr 28
        acc += ((a12 * a13) shl 1) + q12 * p13 + q13 * p12
        val t11 = acc and MASK28
        acc = acc ushr 28
        acc += a13 * a13 + q13 * p13
        val t12 = acc and MASK28
        acc = acc ushr 28
        val t13 = acc
        var y = t0 - p0; val d0 = y and MASK28
        y = t1 - p1 + (y shr 63); val d1 = y and MASK28
        y = t2 - p2 + (y shr 63); val d2 = y and MASK28
        y = t3 - p3 + (y shr 63); val d3 = y and MASK28
        y = t4 - p4 + (y shr 63); val d4 = y and MASK28
        y = t5 - p5 + (y shr 63); val d5 = y and MASK28
        y = t6 - p6 + (y shr 63); val d6 = y and MASK28
        y = t7 - p7 + (y shr 63); val d7 = y and MASK28
        y = t8 - p8 + (y shr 63); val d8 = y and MASK28
        y = t9 - p9 + (y shr 63); val d9 = y and MASK28
        y = t10 - p10 + (y shr 63); val d10 = y and MASK28
        y = t11 - p11 + (y shr 63); val d11 = y and MASK28
        y = t12 - p12 + (y shr 63); val d12 = y and MASK28
        y = t13 - p13 + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8; m[r + 9] = d9; m[r + 10] = d10; m[r + 11] = d11; m[r + 12] = d12; m[r + 13] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8; m[r + 9] = t9; m[r + 10] = t10; m[r + 11] = t11; m[r + 12] = t12; m[r + 13] = t13
        }
    }

    override fun add(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        val p = this.p
        var x = m[a] + m[b]; val s0 = x and MASK28
        x = (x ushr 28) + m[a + 1] + m[b + 1]; val s1 = x and MASK28
        x = (x ushr 28) + m[a + 2] + m[b + 2]; val s2 = x and MASK28
        x = (x ushr 28) + m[a + 3] + m[b + 3]; val s3 = x and MASK28
        x = (x ushr 28) + m[a + 4] + m[b + 4]; val s4 = x and MASK28
        x = (x ushr 28) + m[a + 5] + m[b + 5]; val s5 = x and MASK28
        x = (x ushr 28) + m[a + 6] + m[b + 6]; val s6 = x and MASK28
        x = (x ushr 28) + m[a + 7] + m[b + 7]; val s7 = x and MASK28
        x = (x ushr 28) + m[a + 8] + m[b + 8]; val s8 = x and MASK28
        x = (x ushr 28) + m[a + 9] + m[b + 9]; val s9 = x and MASK28
        x = (x ushr 28) + m[a + 10] + m[b + 10]; val s10 = x and MASK28
        x = (x ushr 28) + m[a + 11] + m[b + 11]; val s11 = x and MASK28
        x = (x ushr 28) + m[a + 12] + m[b + 12]; val s12 = x and MASK28
        val s13 = (x ushr 28) + m[a + 13] + m[b + 13]
        var y = s0 - p[0]; val d0 = y and MASK28
        y = s1 - p[1] + (y shr 63); val d1 = y and MASK28
        y = s2 - p[2] + (y shr 63); val d2 = y and MASK28
        y = s3 - p[3] + (y shr 63); val d3 = y and MASK28
        y = s4 - p[4] + (y shr 63); val d4 = y and MASK28
        y = s5 - p[5] + (y shr 63); val d5 = y and MASK28
        y = s6 - p[6] + (y shr 63); val d6 = y and MASK28
        y = s7 - p[7] + (y shr 63); val d7 = y and MASK28
        y = s8 - p[8] + (y shr 63); val d8 = y and MASK28
        y = s9 - p[9] + (y shr 63); val d9 = y and MASK28
        y = s10 - p[10] + (y shr 63); val d10 = y and MASK28
        y = s11 - p[11] + (y shr 63); val d11 = y and MASK28
        y = s12 - p[12] + (y shr 63); val d12 = y and MASK28
        y = s13 - p[13] + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8; m[r + 9] = d9; m[r + 10] = d10; m[r + 11] = d11; m[r + 12] = d12; m[r + 13] = y
        } else {
            m[r] = s0; m[r + 1] = s1; m[r + 2] = s2; m[r + 3] = s3; m[r + 4] = s4; m[r + 5] = s5; m[r + 6] = s6; m[r + 7] = s7; m[r + 8] = s8; m[r + 9] = s9; m[r + 10] = s10; m[r + 11] = s11; m[r + 12] = s12; m[r + 13] = s13
        }
    }

    override fun sub(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        var x = m[a] - m[b]; val d0 = x and MASK28
        x = m[a + 1] - m[b + 1] + (x shr 63); val d1 = x and MASK28
        x = m[a + 2] - m[b + 2] + (x shr 63); val d2 = x and MASK28
        x = m[a + 3] - m[b + 3] + (x shr 63); val d3 = x and MASK28
        x = m[a + 4] - m[b + 4] + (x shr 63); val d4 = x and MASK28
        x = m[a + 5] - m[b + 5] + (x shr 63); val d5 = x and MASK28
        x = m[a + 6] - m[b + 6] + (x shr 63); val d6 = x and MASK28
        x = m[a + 7] - m[b + 7] + (x shr 63); val d7 = x and MASK28
        x = m[a + 8] - m[b + 8] + (x shr 63); val d8 = x and MASK28
        x = m[a + 9] - m[b + 9] + (x shr 63); val d9 = x and MASK28
        x = m[a + 10] - m[b + 10] + (x shr 63); val d10 = x and MASK28
        x = m[a + 11] - m[b + 11] + (x shr 63); val d11 = x and MASK28
        x = m[a + 12] - m[b + 12] + (x shr 63); val d12 = x and MASK28
        x = m[a + 13] - m[b + 13] + (x shr 63); val d13 = x and MASK28
        if (x < 0) {
            val p = this.p
            var y = d0 + p[0]; m[r] = y and MASK28
            y = (y ushr 28) + d1 + p[1]; m[r + 1] = y and MASK28
            y = (y ushr 28) + d2 + p[2]; m[r + 2] = y and MASK28
            y = (y ushr 28) + d3 + p[3]; m[r + 3] = y and MASK28
            y = (y ushr 28) + d4 + p[4]; m[r + 4] = y and MASK28
            y = (y ushr 28) + d5 + p[5]; m[r + 5] = y and MASK28
            y = (y ushr 28) + d6 + p[6]; m[r + 6] = y and MASK28
            y = (y ushr 28) + d7 + p[7]; m[r + 7] = y and MASK28
            y = (y ushr 28) + d8 + p[8]; m[r + 8] = y and MASK28
            y = (y ushr 28) + d9 + p[9]; m[r + 9] = y and MASK28
            y = (y ushr 28) + d10 + p[10]; m[r + 10] = y and MASK28
            y = (y ushr 28) + d11 + p[11]; m[r + 11] = y and MASK28
            y = (y ushr 28) + d12 + p[12]; m[r + 12] = y and MASK28
            y = (y ushr 28) + d13 + p[13]; m[r + 13] = y and MASK28
        } else {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8; m[r + 9] = d9; m[r + 10] = d10; m[r + 11] = d11; m[r + 12] = d12; m[r + 13] = d13
        }
    }
}

/** secp256k1 base field: the reduction multiplies by limbs of 2^256 - 2^32 - 977 with shifts. */
internal class FpSecp256k1 : Fp9(BigInteger("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f", 16)) {
    override fun mul(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]
        val b0 = m[b + 0]; val b1 = m[b + 1]; val b2 = m[b + 2]; val b3 = m[b + 3]; val b4 = m[b + 4]; val b5 = m[b + 5]; val b6 = m[b + 6]; val b7 = m[b + 7]; val b8 = m[b + 8]
        var acc = 0L
        acc += a0 * b0
        val q0 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q0 * 0x1ffffc2fL) ushr 29
        acc += a0 * b1 + a1 * b0 + ((q0 shl 29) - (q0 shl 3) - q0)
        val q1 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q1 * 0x1ffffc2fL) ushr 29
        acc += a0 * b2 + a1 * b1 + a2 * b0 + ((q0 shl 29) - q0) + ((q1 shl 29) - (q1 shl 3) - q1)
        val q2 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q2 * 0x1ffffc2fL) ushr 29
        acc += a0 * b3 + a1 * b2 + a2 * b1 + a3 * b0 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - (q2 shl 3) - q2)
        val q3 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q3 * 0x1ffffc2fL) ushr 29
        acc += a0 * b4 + a1 * b3 + a2 * b2 + a3 * b1 + a4 * b0 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - (q3 shl 3) - q3)
        val q4 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q4 * 0x1ffffc2fL) ushr 29
        acc += a0 * b5 + a1 * b4 + a2 * b3 + a3 * b2 + a4 * b1 + a5 * b0 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - (q4 shl 3) - q4)
        val q5 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q5 * 0x1ffffc2fL) ushr 29
        acc += a0 * b6 + a1 * b5 + a2 * b4 + a3 * b3 + a4 * b2 + a5 * b1 + a6 * b0 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - (q5 shl 3) - q5)
        val q6 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q6 * 0x1ffffc2fL) ushr 29
        acc += a0 * b7 + a1 * b6 + a2 * b5 + a3 * b4 + a4 * b3 + a5 * b2 + a6 * b1 + a7 * b0 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - (q6 shl 3) - q6)
        val q7 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q7 * 0x1ffffc2fL) ushr 29
        acc += a0 * b8 + a1 * b7 + a2 * b6 + a3 * b5 + a4 * b4 + a5 * b3 + a6 * b2 + a7 * b1 + a8 * b0 + ((q0 shl 24) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - (q7 shl 3) - q7)
        val q8 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q8 * 0x1ffffc2fL) ushr 29
        acc += a1 * b8 + a2 * b7 + a3 * b6 + a4 * b5 + a5 * b4 + a6 * b3 + a7 * b2 + a8 * b1 + ((q1 shl 24) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - (q8 shl 3) - q8)
        val t0 = acc and MASK29
        acc = acc ushr 29
        acc += a2 * b8 + a3 * b7 + a4 * b6 + a5 * b5 + a6 * b4 + a7 * b3 + a8 * b2 + ((q2 shl 24) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t1 = acc and MASK29
        acc = acc ushr 29
        acc += a3 * b8 + a4 * b7 + a5 * b6 + a6 * b5 + a7 * b4 + a8 * b3 + ((q3 shl 24) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t2 = acc and MASK29
        acc = acc ushr 29
        acc += a4 * b8 + a5 * b7 + a6 * b6 + a7 * b5 + a8 * b4 + ((q4 shl 24) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t3 = acc and MASK29
        acc = acc ushr 29
        acc += a5 * b8 + a6 * b7 + a7 * b6 + a8 * b5 + ((q5 shl 24) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t4 = acc and MASK29
        acc = acc ushr 29
        acc += a6 * b8 + a7 * b7 + a8 * b6 + ((q6 shl 24) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t5 = acc and MASK29
        acc = acc ushr 29
        acc += a7 * b8 + a8 * b7 + ((q7 shl 24) - q7) + ((q8 shl 29) - q8)
        val t6 = acc and MASK29
        acc = acc ushr 29
        acc += a8 * b8 + ((q8 shl 24) - q8)
        val t7 = acc and MASK29
        acc = acc ushr 29
        val t8 = acc
        var y = t0 - 0x1ffffc2fL; val d0 = y and MASK29
        y = t1 - 0x1ffffff7L + (y shr 63); val d1 = y and MASK29
        y = t2 - 0x1fffffffL + (y shr 63); val d2 = y and MASK29
        y = t3 - 0x1fffffffL + (y shr 63); val d3 = y and MASK29
        y = t4 - 0x1fffffffL + (y shr 63); val d4 = y and MASK29
        y = t5 - 0x1fffffffL + (y shr 63); val d5 = y and MASK29
        y = t6 - 0x1fffffffL + (y shr 63); val d6 = y and MASK29
        y = t7 - 0x1fffffffL + (y shr 63); val d7 = y and MASK29
        y = t8 - 0xffffffL + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8
        }
    }

    override fun sqr(s: Arena, r: Int, a: Int) {
        val m = s.m
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]
        var acc = 0L
        acc += a0 * a0
        val q0 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q0 * 0x1ffffc2fL) ushr 29
        acc += ((a0 * a1) shl 1) + ((q0 shl 29) - (q0 shl 3) - q0)
        val q1 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q1 * 0x1ffffc2fL) ushr 29
        acc += ((a0 * a2) shl 1) + a1 * a1 + ((q0 shl 29) - q0) + ((q1 shl 29) - (q1 shl 3) - q1)
        val q2 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q2 * 0x1ffffc2fL) ushr 29
        acc += ((a0 * a3 + a1 * a2) shl 1) + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - (q2 shl 3) - q2)
        val q3 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q3 * 0x1ffffc2fL) ushr 29
        acc += ((a0 * a4 + a1 * a3) shl 1) + a2 * a2 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - (q3 shl 3) - q3)
        val q4 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q4 * 0x1ffffc2fL) ushr 29
        acc += ((a0 * a5 + a1 * a4 + a2 * a3) shl 1) + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - (q4 shl 3) - q4)
        val q5 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q5 * 0x1ffffc2fL) ushr 29
        acc += ((a0 * a6 + a1 * a5 + a2 * a4) shl 1) + a3 * a3 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - (q5 shl 3) - q5)
        val q6 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q6 * 0x1ffffc2fL) ushr 29
        acc += ((a0 * a7 + a1 * a6 + a2 * a5 + a3 * a4) shl 1) + ((q0 shl 29) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - (q6 shl 3) - q6)
        val q7 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q7 * 0x1ffffc2fL) ushr 29
        acc += ((a0 * a8 + a1 * a7 + a2 * a6 + a3 * a5) shl 1) + a4 * a4 + ((q0 shl 24) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - (q7 shl 3) - q7)
        val q8 = ((acc and MASK29) * 0x12253531L) and MASK29
        acc = (acc + q8 * 0x1ffffc2fL) ushr 29
        acc += ((a1 * a8 + a2 * a7 + a3 * a6 + a4 * a5) shl 1) + ((q1 shl 24) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - (q8 shl 3) - q8)
        val t0 = acc and MASK29
        acc = acc ushr 29
        acc += ((a2 * a8 + a3 * a7 + a4 * a6) shl 1) + a5 * a5 + ((q2 shl 24) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t1 = acc and MASK29
        acc = acc ushr 29
        acc += ((a3 * a8 + a4 * a7 + a5 * a6) shl 1) + ((q3 shl 24) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t2 = acc and MASK29
        acc = acc ushr 29
        acc += ((a4 * a8 + a5 * a7) shl 1) + a6 * a6 + ((q4 shl 24) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t3 = acc and MASK29
        acc = acc ushr 29
        acc += ((a5 * a8 + a6 * a7) shl 1) + ((q5 shl 24) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t4 = acc and MASK29
        acc = acc ushr 29
        acc += ((a6 * a8) shl 1) + a7 * a7 + ((q6 shl 24) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t5 = acc and MASK29
        acc = acc ushr 29
        acc += ((a7 * a8) shl 1) + ((q7 shl 24) - q7) + ((q8 shl 29) - q8)
        val t6 = acc and MASK29
        acc = acc ushr 29
        acc += a8 * a8 + ((q8 shl 24) - q8)
        val t7 = acc and MASK29
        acc = acc ushr 29
        val t8 = acc
        var y = t0 - 0x1ffffc2fL; val d0 = y and MASK29
        y = t1 - 0x1ffffff7L + (y shr 63); val d1 = y and MASK29
        y = t2 - 0x1fffffffL + (y shr 63); val d2 = y and MASK29
        y = t3 - 0x1fffffffL + (y shr 63); val d3 = y and MASK29
        y = t4 - 0x1fffffffL + (y shr 63); val d4 = y and MASK29
        y = t5 - 0x1fffffffL + (y shr 63); val d5 = y and MASK29
        y = t6 - 0x1fffffffL + (y shr 63); val d6 = y and MASK29
        y = t7 - 0x1fffffffL + (y shr 63); val d7 = y and MASK29
        y = t8 - 0xffffffL + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8
        }
    }
}

/** P-256 base field: -1/p = 1 modulo the limb radix and every limb of p is a shift pattern. */
internal class FpP256 : Fp9(BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)) {
    override fun mul(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]
        val b0 = m[b + 0]; val b1 = m[b + 1]; val b2 = m[b + 2]; val b3 = m[b + 3]; val b4 = m[b + 4]; val b5 = m[b + 5]; val b6 = m[b + 6]; val b7 = m[b + 7]; val b8 = m[b + 8]
        var acc = 0L
        acc += a0 * b0
        val q0 = acc and MASK29
        acc = (acc + ((q0 shl 29) - q0)) ushr 29
        acc += a0 * b1 + a1 * b0 + ((q0 shl 29) - q0)
        val q1 = acc and MASK29
        acc = (acc + ((q1 shl 29) - q1)) ushr 29
        acc += a0 * b2 + a1 * b1 + a2 * b0 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1)
        val q2 = acc and MASK29
        acc = (acc + ((q2 shl 29) - q2)) ushr 29
        acc += a0 * b3 + a1 * b2 + a2 * b1 + a3 * b0 + ((q0 shl 9) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2)
        val q3 = acc and MASK29
        acc = (acc + ((q3 shl 29) - q3)) ushr 29
        acc += a0 * b4 + a1 * b3 + a2 * b2 + a3 * b1 + a4 * b0 + ((q1 shl 9) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3)
        val q4 = acc and MASK29
        acc = (acc + ((q4 shl 29) - q4)) ushr 29
        acc += a0 * b5 + a1 * b4 + a2 * b3 + a3 * b2 + a4 * b1 + a5 * b0 + ((q2 shl 9) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4)
        val q5 = acc and MASK29
        acc = (acc + ((q5 shl 29) - q5)) ushr 29
        acc += a0 * b6 + a1 * b5 + a2 * b4 + a3 * b3 + a4 * b2 + a5 * b1 + a6 * b0 + (q0 shl 18) + ((q3 shl 9) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5)
        val q6 = acc and MASK29
        acc = (acc + ((q6 shl 29) - q6)) ushr 29
        acc += a0 * b7 + a1 * b6 + a2 * b5 + a3 * b4 + a4 * b3 + a5 * b2 + a6 * b1 + a7 * b0 + ((q0 shl 29) - (q0 shl 21)) + (q1 shl 18) + ((q4 shl 9) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6)
        val q7 = acc and MASK29
        acc = (acc + ((q7 shl 29) - q7)) ushr 29
        acc += a0 * b8 + a1 * b7 + a2 * b6 + a3 * b5 + a4 * b4 + a5 * b3 + a6 * b2 + a7 * b1 + a8 * b0 + ((q0 shl 24) - q0) + ((q1 shl 29) - (q1 shl 21)) + (q2 shl 18) + ((q5 shl 9) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7)
        val q8 = acc and MASK29
        acc = (acc + ((q8 shl 29) - q8)) ushr 29
        acc += a1 * b8 + a2 * b7 + a3 * b6 + a4 * b5 + a5 * b4 + a6 * b3 + a7 * b2 + a8 * b1 + ((q1 shl 24) - q1) + ((q2 shl 29) - (q2 shl 21)) + (q3 shl 18) + ((q6 shl 9) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t0 = acc and MASK29
        acc = acc ushr 29
        acc += a2 * b8 + a3 * b7 + a4 * b6 + a5 * b5 + a6 * b4 + a7 * b3 + a8 * b2 + ((q2 shl 24) - q2) + ((q3 shl 29) - (q3 shl 21)) + (q4 shl 18) + ((q7 shl 9) - q7) + ((q8 shl 29) - q8)
        val t1 = acc and MASK29
        acc = acc ushr 29
        acc += a3 * b8 + a4 * b7 + a5 * b6 + a6 * b5 + a7 * b4 + a8 * b3 + ((q3 shl 24) - q3) + ((q4 shl 29) - (q4 shl 21)) + (q5 shl 18) + ((q8 shl 9) - q8)
        val t2 = acc and MASK29
        acc = acc ushr 29
        acc += a4 * b8 + a5 * b7 + a6 * b6 + a7 * b5 + a8 * b4 + ((q4 shl 24) - q4) + ((q5 shl 29) - (q5 shl 21)) + (q6 shl 18)
        val t3 = acc and MASK29
        acc = acc ushr 29
        acc += a5 * b8 + a6 * b7 + a7 * b6 + a8 * b5 + ((q5 shl 24) - q5) + ((q6 shl 29) - (q6 shl 21)) + (q7 shl 18)
        val t4 = acc and MASK29
        acc = acc ushr 29
        acc += a6 * b8 + a7 * b7 + a8 * b6 + ((q6 shl 24) - q6) + ((q7 shl 29) - (q7 shl 21)) + (q8 shl 18)
        val t5 = acc and MASK29
        acc = acc ushr 29
        acc += a7 * b8 + a8 * b7 + ((q7 shl 24) - q7) + ((q8 shl 29) - (q8 shl 21))
        val t6 = acc and MASK29
        acc = acc ushr 29
        acc += a8 * b8 + ((q8 shl 24) - q8)
        val t7 = acc and MASK29
        acc = acc ushr 29
        val t8 = acc
        var y = t0 - 0x1fffffffL; val d0 = y and MASK29
        y = t1 - 0x1fffffffL + (y shr 63); val d1 = y and MASK29
        y = t2 - 0x1fffffffL + (y shr 63); val d2 = y and MASK29
        y = t3 - 0x1ffL + (y shr 63); val d3 = y and MASK29
        y = t4 - 0x0L + (y shr 63); val d4 = y and MASK29
        y = t5 - 0x0L + (y shr 63); val d5 = y and MASK29
        y = t6 - 0x40000L + (y shr 63); val d6 = y and MASK29
        y = t7 - 0x1fe00000L + (y shr 63); val d7 = y and MASK29
        y = t8 - 0xffffffL + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8
        }
    }

    override fun sqr(s: Arena, r: Int, a: Int) {
        val m = s.m
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]
        var acc = 0L
        acc += a0 * a0
        val q0 = acc and MASK29
        acc = (acc + ((q0 shl 29) - q0)) ushr 29
        acc += ((a0 * a1) shl 1) + ((q0 shl 29) - q0)
        val q1 = acc and MASK29
        acc = (acc + ((q1 shl 29) - q1)) ushr 29
        acc += ((a0 * a2) shl 1) + a1 * a1 + ((q0 shl 29) - q0) + ((q1 shl 29) - q1)
        val q2 = acc and MASK29
        acc = (acc + ((q2 shl 29) - q2)) ushr 29
        acc += ((a0 * a3 + a1 * a2) shl 1) + ((q0 shl 9) - q0) + ((q1 shl 29) - q1) + ((q2 shl 29) - q2)
        val q3 = acc and MASK29
        acc = (acc + ((q3 shl 29) - q3)) ushr 29
        acc += ((a0 * a4 + a1 * a3) shl 1) + a2 * a2 + ((q1 shl 9) - q1) + ((q2 shl 29) - q2) + ((q3 shl 29) - q3)
        val q4 = acc and MASK29
        acc = (acc + ((q4 shl 29) - q4)) ushr 29
        acc += ((a0 * a5 + a1 * a4 + a2 * a3) shl 1) + ((q2 shl 9) - q2) + ((q3 shl 29) - q3) + ((q4 shl 29) - q4)
        val q5 = acc and MASK29
        acc = (acc + ((q5 shl 29) - q5)) ushr 29
        acc += ((a0 * a6 + a1 * a5 + a2 * a4) shl 1) + a3 * a3 + (q0 shl 18) + ((q3 shl 9) - q3) + ((q4 shl 29) - q4) + ((q5 shl 29) - q5)
        val q6 = acc and MASK29
        acc = (acc + ((q6 shl 29) - q6)) ushr 29
        acc += ((a0 * a7 + a1 * a6 + a2 * a5 + a3 * a4) shl 1) + ((q0 shl 29) - (q0 shl 21)) + (q1 shl 18) + ((q4 shl 9) - q4) + ((q5 shl 29) - q5) + ((q6 shl 29) - q6)
        val q7 = acc and MASK29
        acc = (acc + ((q7 shl 29) - q7)) ushr 29
        acc += ((a0 * a8 + a1 * a7 + a2 * a6 + a3 * a5) shl 1) + a4 * a4 + ((q0 shl 24) - q0) + ((q1 shl 29) - (q1 shl 21)) + (q2 shl 18) + ((q5 shl 9) - q5) + ((q6 shl 29) - q6) + ((q7 shl 29) - q7)
        val q8 = acc and MASK29
        acc = (acc + ((q8 shl 29) - q8)) ushr 29
        acc += ((a1 * a8 + a2 * a7 + a3 * a6 + a4 * a5) shl 1) + ((q1 shl 24) - q1) + ((q2 shl 29) - (q2 shl 21)) + (q3 shl 18) + ((q6 shl 9) - q6) + ((q7 shl 29) - q7) + ((q8 shl 29) - q8)
        val t0 = acc and MASK29
        acc = acc ushr 29
        acc += ((a2 * a8 + a3 * a7 + a4 * a6) shl 1) + a5 * a5 + ((q2 shl 24) - q2) + ((q3 shl 29) - (q3 shl 21)) + (q4 shl 18) + ((q7 shl 9) - q7) + ((q8 shl 29) - q8)
        val t1 = acc and MASK29
        acc = acc ushr 29
        acc += ((a3 * a8 + a4 * a7 + a5 * a6) shl 1) + ((q3 shl 24) - q3) + ((q4 shl 29) - (q4 shl 21)) + (q5 shl 18) + ((q8 shl 9) - q8)
        val t2 = acc and MASK29
        acc = acc ushr 29
        acc += ((a4 * a8 + a5 * a7) shl 1) + a6 * a6 + ((q4 shl 24) - q4) + ((q5 shl 29) - (q5 shl 21)) + (q6 shl 18)
        val t3 = acc and MASK29
        acc = acc ushr 29
        acc += ((a5 * a8 + a6 * a7) shl 1) + ((q5 shl 24) - q5) + ((q6 shl 29) - (q6 shl 21)) + (q7 shl 18)
        val t4 = acc and MASK29
        acc = acc ushr 29
        acc += ((a6 * a8) shl 1) + a7 * a7 + ((q6 shl 24) - q6) + ((q7 shl 29) - (q7 shl 21)) + (q8 shl 18)
        val t5 = acc and MASK29
        acc = acc ushr 29
        acc += ((a7 * a8) shl 1) + ((q7 shl 24) - q7) + ((q8 shl 29) - (q8 shl 21))
        val t6 = acc and MASK29
        acc = acc ushr 29
        acc += a8 * a8 + ((q8 shl 24) - q8)
        val t7 = acc and MASK29
        acc = acc ushr 29
        val t8 = acc
        var y = t0 - 0x1fffffffL; val d0 = y and MASK29
        y = t1 - 0x1fffffffL + (y shr 63); val d1 = y and MASK29
        y = t2 - 0x1fffffffL + (y shr 63); val d2 = y and MASK29
        y = t3 - 0x1ffL + (y shr 63); val d3 = y and MASK29
        y = t4 - 0x0L + (y shr 63); val d4 = y and MASK29
        y = t5 - 0x0L + (y shr 63); val d5 = y and MASK29
        y = t6 - 0x40000L + (y shr 63); val d6 = y and MASK29
        y = t7 - 0x1fe00000L + (y shr 63); val d7 = y and MASK29
        y = t8 - 0xffffffL + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8
        }
    }
}
