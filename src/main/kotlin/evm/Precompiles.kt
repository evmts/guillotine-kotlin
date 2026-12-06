package evm

import java.math.BigInteger
import java.security.MessageDigest

class PrecompileResult(val success: Boolean, val gasLeft: Long, val output: ByteArray)

object Precompiles {
    private val failure = PrecompileResult(false, 0, EMPTY_PRECOMPILE_BYTES)
    fun active(id: Int, fork: Int): Boolean = when (id) {
        in 1..4 -> true
        in 5..8 -> fork >= Fork.BYZANTIUM
        9 -> fork >= Fork.ISTANBUL
        10 -> fork >= Fork.CANCUN
        in 11..17 -> fork >= Fork.PRAGUE
        256 -> fork >= Fork.OSAKA
        else -> false
    }

    fun run(id: Int, input: ByteArray, gas: Long, fork: Int): PrecompileResult? {
        if (!active(id,fork)) return null
        val n = input.size
        val words = (n.toLong() + 31) / 32
        val istanbul = fork >= Fork.ISTANBUL
        val cost: Long = when (id) {
            1 -> 3000
            2 -> 60 + 12 * words
            3 -> 600 + 120 * words
            4 -> 15 + 3 * words
            5 -> return modExp(input, gas, fork)
            6 -> if (istanbul) 150 else 500
            7 -> if (istanbul) 6000 else 40000
            8 -> if (n % 192 != 0) return failure else
                if (istanbul) 45000L + 34000L * (n / 192) else 100000L + 80000L * (n / 192)
            9 -> if (n != 213 || input[212].toInt() !in 0..1) return failure else readUnsigned(input,0,4).toLong()
            10 -> if (n != 192) return failure else 50000
            11 -> if (n != 256) return failure else 375
            12 -> if (n == 0 || n % 160 != 0) return failure else msmGas(n / 160,12000,g1Discount)
            13 -> if (n != 512) return failure else 600
            14 -> if (n == 0 || n % 288 != 0) return failure else msmGas(n / 288,22500,g2Discount)
            15 -> if (n == 0 || n % 384 != 0) return failure else 37700L + 32600L * (n / 384)
            16 -> if (n != 64) return failure else 5500
            17 -> if (n != 128) return failure else 23800
            else -> 6900
        }
        if (cost > gas) return failure
        val out = try {
            when (id) {
                1 -> Signatures.recover(input,Keccak())
                2 -> MessageDigest.getInstance("SHA-256").digest(input)
                3 -> PrecompileHashes.ripemd160(input)
                4 -> input.copyOf()
                6, 7, 8 -> bn254(id, input)
                9 -> PrecompileHashes.blake2f(input,cost)
                10 -> Kzg.evaluate(input)
                256 -> Signatures.p256Verify(input)
                else -> bls(id, input)
            }
        } catch (_: IllegalArgumentException) {
            return failure
        }
        return PrecompileResult(true,gas-cost,out)
    }

    private fun modExp(input: ByteArray, gas: Long, fork: Int): PrecompileResult {
        val b = readUnsigned(input,0,32)
        val e = readUnsigned(input,32,32)
        val m = readUnsigned(input,64,32)
        val largest = maxOf(b,m)
        val osaka = fork >= Fork.OSAKA
        val berlin = fork >= Fork.BERLIN
        if (osaka && maxOf(largest,e) > BigInteger.valueOf(1024)) return failure
        val headLen = minOf(e,BigInteger.valueOf(32)).toInt()
        val dataSize = BigInteger.valueOf(input.size.toLong())
        val exponentAt = b + BigInteger.valueOf(96)
        val head = if (exponentAt >= dataSize) ZERO else readUnsigned(input,exponentAt.toInt(),headLen)
        val tail = (e - BigInteger.valueOf(32)).max(ZERO).shiftLeft(if (osaka) 4 else 3)
        val iterations = (tail + BigInteger.valueOf(maxOf(0,head.bitLength()-1).toLong())).max(ONE)
        val words = (largest + BigInteger.valueOf(7)).shiftRight(3)
        val complexity = when {
            osaka -> if (largest <= BigInteger.valueOf(32)) BigInteger.valueOf(16) else words.pow(2).shiftLeft(1)
            berlin -> words.pow(2)
            largest <= BigInteger.valueOf(64) -> largest.pow(2)
            largest <= BigInteger.valueOf(1024) -> largest.pow(2).shiftRight(2) + largest * BigInteger.valueOf(96) - BigInteger.valueOf(3072)
            else -> largest.pow(2).shiftRight(4) + largest * BigInteger.valueOf(480) - BigInteger.valueOf(199680)
        }
        val raw = complexity * iterations
        val cost = when {
            osaka -> raw.max(BigInteger.valueOf(500))
            berlin -> (raw / THREE).max(BigInteger.valueOf(200))
            else -> raw / BigInteger.valueOf(20)
        }
        if (cost > BigInteger.valueOf(gas) || m.bitLength() > 31) return failure
        val out = ByteArray(m.toInt())
        val modulusAt = exponentAt + e
        if (out.isNotEmpty() && modulusAt < dataSize) {
            val modulus = readUnsigned(input,modulusAt.toInt(),m.toInt())
            if (modulus > ONE) {
                val base = readUnsigned(input,96,b.toInt())
                val exponent = readUnsigned(input,exponentAt.toInt(),e.toInt())
                base.modPow(exponent,modulus).writeFixed(out,0,out.size)
            }
        }
        return PrecompileResult(true,gas-cost.toLong(),out)
    }

    private fun bn254(id: Int, input: ByteArray): ByteArray {
        val c = PairingCurves.bn
        return when (id) {
            6 -> c.base.encode(c.base.add(c.base.read(input,0,32),c.base.read(input,64,32)),32)
            7 -> c.base.encode(c.base.mul(c.base.read(input,0,32),readUnsigned(input,64,32)),32)
            else -> {
                val pairs = ArrayList<Pair<Affine?,TwistPoint?>>(input.size / 192)
                for (i in input.indices step 192) {
                    val g = c.base.read(input,i,32)
                    val q = c.read2(input,i+64,32,true)
                    require(c.multiply(q,c.base.r) == null)
                    pairs.add(Pair(g,q))
                }
                booleanWord(c.pairingCheck(pairs))
            }
        }
    }

    private fun bls(id: Int, input: ByteArray): ByteArray {
        val c = PairingCurves.bls
        return when (id) {
            11 -> c.base.encode(c.base.add(c.base.read(input,0,64),c.base.read(input,128,64)),64)
            12 -> {
                var sum: Affine? = null
                for (i in input.indices step 160) {
                    val g = c.base.read(input,i,64)
                    require(c.base.mul(g,c.base.r) == null)
                    sum = c.base.add(sum,c.base.mul(g,readUnsigned(input,i+128,32)))
                }
                c.base.encode(sum,64)
            }
            13 -> c.encode2(c.addPoint(c.read2(input,0,64,false),c.read2(input,256,64,false)))
            14 -> {
                var sum: TwistPoint? = null
                for (i in input.indices step 288) {
                    val q = c.read2(input,i,64,false)
                    require(c.multiply(q,c.base.r) == null)
                    sum = c.addPoint(sum,c.multiply(q,readUnsigned(input,i+256,32)))
                }
                c.encode2(sum)
            }
            15 -> {
                val pairs = ArrayList<Pair<Affine?,TwistPoint?>>(input.size / 384)
                for (i in input.indices step 384) {
                    val g = c.base.read(input,i,64)
                    val q = c.read2(input,i+128,64,false)
                    require(c.base.mul(g,c.base.r) == null && c.multiply(q,c.base.r) == null)
                    pairs.add(Pair(g,q))
                }
                booleanWord(c.pairingCheck(pairs))
            }
            16 -> c.base.encode(BlsMap.g1(Fp2(c.field(input,0,64),ZERO)),64)
            else -> c.encode2(BlsMap.g2(c.field2(input,0,64,false)))
        }
    }

    private fun msmGas(k: Int, price: Int, table: IntArray): Long =
        k.toLong() * price * table[minOf(k,table.size)-1] / 1000
    private val g1Discount = intArrayOf(
    1000, 949, 848, 797, 764, 750, 738, 728, 719, 712, 705, 698, 692, 687, 682, 677, 673, 669, 665, 661, 658, 654,
    651, 648, 645, 642, 640, 637, 635, 632, 630, 627, 625, 623, 621, 619, 617, 615, 613, 611, 609, 608, 606, 604,
    603, 601, 599, 598, 596, 595, 593, 592, 591, 589, 588, 586, 585, 584, 582, 581, 580, 579, 577, 576, 575, 574,
    573, 572, 570, 569, 568, 567, 566, 565, 564, 563, 562, 561, 560, 559, 558, 557, 556, 555, 554, 553, 552, 551,
    550, 549, 548, 547, 547, 546, 545, 544, 543, 542, 541, 540, 540, 539, 538, 537, 536, 536, 535, 534, 533, 532,
    532, 531, 530, 529, 528, 528, 527, 526, 525, 525, 524, 523, 522, 522, 521, 520, 520, 519)
    private val g2Discount = intArrayOf(
    1000, 1000, 923, 884, 855, 832, 812, 796, 782, 770, 759, 749, 740, 732, 724, 717, 711, 704, 699, 693, 688, 683,
    679, 674, 670, 666, 663, 659, 655, 652, 649, 646, 643, 640, 637, 634, 632, 629, 627, 624, 622, 620, 618, 615,
    613, 611, 609, 607, 606, 604, 602, 600, 598, 597, 595, 593, 592, 590, 589, 587, 586, 584, 583, 582, 580, 579,
    578, 576, 575, 574, 573, 571, 570, 569, 568, 567, 566, 565, 563, 562, 561, 560, 559, 558, 557, 556, 555, 554,
    553, 552, 552, 551, 550, 549, 548, 547, 546, 545, 545, 544, 543, 542, 541, 541, 540, 539, 538, 537, 537, 536,
    535, 535, 534, 533, 532, 532, 531, 530, 530, 529, 528, 528, 527, 526, 526, 525, 524, 524)
}
