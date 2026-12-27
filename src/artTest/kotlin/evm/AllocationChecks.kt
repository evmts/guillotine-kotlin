@file:Suppress("DEPRECATION")

package evm

import android.os.Debug

@Volatile private var retained: ByteArray? = null

private inline fun allocations(label: String, block: () -> Unit): Int {
    Debug.startAllocCounting()
    val before = Debug.getThreadAllocCount()
    val bytesBefore = Debug.getThreadAllocSize()
    block()
    val count = Debug.getThreadAllocCount() - before
    val bytes = Debug.getThreadAllocSize() - bytesBefore
    Debug.stopAllocCounting()
    println("ART $label objects=$count bytes=$bytes")
    return count
}

fun main() {
    val positive = allocations("positive_control") { repeat(100) { retained = ByteArray(64) } }
    check(positive >= 100) { "ART thread allocation counter is inactive" }

    // Count down from 4096. Each iteration stores a word, hashes 32 bytes, and branches.
    val code = unhex("6110005b805f5260205f205060019003806003575000")
    for (tier in intArrayOf(0,1,-1)) {
        val vm = Vm()
        repeat(4) { check(vm.run(code,10_000_000,tier=tier)) { vm.error.orEmpty() } }
        check(allocations("dispatch_tier_${tier}_32768_iterations") {
            repeat(8) { check(vm.run(code,10_000_000,tier=tier)) }
        } == 0)
    }

    val slots = SlotStore()
    val mark = slots.mark()
    fun slotsRound() {
        for (i in 0 until 1024) {
            val slot = slots.slot(2,i.toLong(),1,2,3)
            slots.warm(slot)
            slots.write(slot,1,2,3,4)
            slots.writeTransient(slot,4,3,2,1)
        }
        slots.revert(mark)
    }
    slotsRound()
    check(allocations("slots_8192_lookups_writes_reverts") { repeat(8) { slotsRound() } } == 0)

    val logs = ReceiptLogs()
    val address = ByteArray(20)
    val topics = LongArray(16) { it.toLong() }
    val memory = ByteArray(128)
    fun logsRound() {
        repeat(128) { logs.append(address,topics,12,4,memory,10,96) }
        logs.revert(0)
    }
    logsRound()
    check(allocations("log4_1024_rlp_encodes") { repeat(8) { logsRound() } } == 0)

    val world = World(Fork.OSAKA,Block(ONE,ZERO,ZERO,ZERO,ZERO,hexInt("ffffff"),ONE),1)
    val caller = world.account(hexInt("1000"))
    val target = world.account(hexInt("1100"))
    caller.exists = true
    target.exists = true
    target.code = byteArrayOf(0)
    // Zero-value STATICCALL to a one-opcode child, discarding its result.
    val call = unhex("5f5f5f5f6111005afa50")
    for (children in intArrayOf(1,512)) {
        caller.code = ByteArray(children * call.size + 1)
        repeat(children) { call.copyInto(caller.code,it*call.size) }
        fun runMessage() = world.message(1,caller,caller,caller.address,ZERO,10000000,NO_BYTES,0xf1,false)
        repeat(4) { check(runMessage().ok) }
        // At most one result object, independent of the number of nested calls.
        check(allocations("host_${children}_staticcalls") { check(runMessage().ok) } <= 1)
    }
}
