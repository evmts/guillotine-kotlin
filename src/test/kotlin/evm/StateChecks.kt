package evm

import java.io.File

fun stateChecks() {
    val logs = ReceiptLogs()
    val address = ByteArray(20) { (it * 11).toByte() }
    val memory = ByteArray(1025) { (it * 113).toByte() }
    val topics = LongArray(16) { 0x1234567890abcdL * it }
    val encoded = ArrayList<ByteArray>()
    val mark = logs.size
    for (n in intArrayOf(0,1,55,56,255,256,999,1)) for (k in 0..4) {
        val off = if (k % 2 == 0) 1 else 2
        logs.append(address,topics,12,k,memory,off,n)
        val topicList = Rlp.list((0 until k).map { Rlp.bytes(topics.wordBytes(12 - it*4)) })
        encoded.add(Rlp.list(listOf(Rlp.bytes(address),topicList,Rlp.bytes(memory.copyOfRange(off,off+n)))))
        check(logs.hash().contentEquals(hashBytes(Rlp.list(encoded))))
    }
    // A nested revert must keep the outer logs and allow a shorter replacement.
    val nestedMark = logs.size
    logs.append(address,topics,12,4,memory,0,999)
    check(logs.size > nestedMark)
    logs.revert(nestedMark)
    check(logs.size == nestedMark)
    check(logs.hash().contentEquals(hashBytes(Rlp.list(encoded))))
    logs.append(address,topics,12,0,memory,0,1)
    encoded.add(Rlp.list(listOf(Rlp.bytes(address),Rlp.list(emptyList()),Rlp.bytes(memory.copyOfRange(0,1)))))
    check(logs.hash().contentEquals(hashBytes(Rlp.list(encoded))))
    logs.revert(mark)
    check(logs.hash().contentEquals(hashBytes(Rlp.list(emptyList()))))
    val slots = SlotStore()
    val first = slots.slot(2,1,2,3,4)
    slots.seed(first,1,2,3,4)
    val begin = slots.mark()
    check(!slots.warm(first))
    check(slots.warm(first))
    slots.write(first,9,8,7,6)
    val child = slots.mark()
    for (i in 0..999) {
        val s = slots.slot(i,i.toLong(),2,3,4)
        slots.writeTransient(s,i.toLong(),0,0,0)
        slots.warm(s)
    }
    slots.writeTransient(first,5,6,7,8)
    slots.revert(child)
    check(slots.transient(first,3) == 0L && slots.slot(2,1,2,3,4) == first)
    check(slots.original(first,3) == 4L && slots.current(first,3) == 6L)
    slots.revert(begin)
    check(slots.current(first,3) == 4L && !slots.warm(first))
    slots.write(first,10,0,0,0)
    slots.endTransaction()
    check(slots.original(first,0) == 10L && !slots.warm(first))
    slots.clear()
    check(slots.current(slots.slot(3,4,3,2,1),0) == 0L)
    val hash = Precompiles.run(3,"abc".toByteArray(),720,Fork.FRONTIER)!!
    check(hash.gasLeft == 0L && hash.output.hex() == "0x0000000000000000000000008eb208f7e05d987a9b044a8e98c6b087f15a0bfc")
    check(Precompiles.run(10,byteArrayOf(),100000,Fork.SHANGHAI) == null)
}

fun precompileVectorChecks() {
    var passed = 0
    for (line in File("build/precompiles.tsv").readLines()) {
        if (line.startsWith('#')) continue
        val row = line.split('\t')
        val r = Precompiles.run(row[0].toInt(),unhex(row[3]),row[2].toLong(),row[1].toInt())!!
        check(r.gasLeft == 0L && if (row[4] == "FAIL") !r.success
            else r.success && r.output.contentEquals(unhex(row[4]))) {
            "precompile 0x${row[0].toInt().toString(16)} ${row[5]} got ok=${r.success} gasLeft=${r.gasLeft} output=${r.output.hex()}"
        }
        passed++
    }
    println("Passed $passed precompile vectors")
}
