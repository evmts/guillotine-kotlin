package evm

/** Contiguous RLP list payload. A frame snapshot only needs the previous byte length. */
internal class ReceiptLogs {
    private var bytes = ByteArray(1024)
    private val keccak = Keccak()
    var size = 0
        private set

    // A 31-bit payload length needs at most five bytes of RLP header.
    private val start = 5

    private fun headerSize(n: Int): Int = if (n <= 55) 1 else 1 + ((32 - Integer.numberOfLeadingZeros(n) + 7) / 8)

    private fun header(at: Int, prefix: Int, n: Int): Int {
        if (n <= 55) {
            bytes[at] = (prefix + n).toByte()
            return at+1
        }
        val count = headerSize(n)-1
        bytes[at] = (prefix + 55 + count).toByte()
        for (i in 1..count) bytes[at+i] = (n ushr ((count-i)*8)).toByte()
        return at+count+1
    }

    private fun grow(end: Int) {
        if (end > bytes.size) bytes = bytes.copyOf(maxOf(end, minOf(Int.MAX_VALUE.toLong(), bytes.size * 2L).toInt()))
    }

    fun append(address: ByteArray, stack: LongArray, firstTopic: Int, topics: Int,
               memory: ByteArray, offset: Int, length: Int) {
        val single = length == 1 && memory[offset] >= 0
        val dataPrefix = if (single) 0 else headerSize(length)
        val topicsLen = topics * 33
        val body = Math.addExact(21 + headerSize(topicsLen) + topicsLen + dataPrefix,length)
        val at = start + size
        val end = Math.addExact(at, Math.addExact(headerSize(body),body))
        grow(end)
        var pos = header(at,192,body)
        bytes[pos++] = 0x94.toByte()
        System.arraycopy(address,0,bytes,pos,20)
        pos += 20
        pos = header(pos,192,topicsLen)
        for (i in 0 until topics) {
            bytes[pos++] = 0xa0.toByte()
            val word = firstTopic-4*i
            for (limb in 3 downTo 0) {
                val x = stack[word+limb]
                for (byte in 7 downTo 0) bytes[pos++] = (x ushr (byte*8)).toByte()
            }
        }
        if (!single) pos = header(pos,128,length)
        if (length > 0) System.arraycopy(memory,offset,bytes,pos,length)
        size = end-start
    }

    fun revert(mark: Int) {
        require(mark in 0..size)
        size = mark
    }

    fun hash(): ByteArray {
        val prefix = headerSize(size)
        header(start - prefix,192,size)
        val digest = ByteArray(32)
        keccak.hash(bytes,start-prefix,prefix+size,digest,0)
        return digest
    }
}
