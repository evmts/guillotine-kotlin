package evm

import java.io.File
import kotlin.system.exitProcess

internal fun sample(w:World,tx:Tx):Outcome {
    val cp=w.checkpoint()
    return try { w.transact(tx) } finally { w.revert(cp) }
}
private fun equivalent(a:Outcome,b:Outcome)=a.ok==b.ok && a.gas==b.gas && a.out.contentEquals(b.out) && a.reason==b.reason

private class UsageError(message:String):IllegalArgumentException(message)

internal fun benchmark(args:Array<String>):Boolean {
    val flags=setOf("--workload","--engine","--mode","--warmup","--iterations",
        "--min-samples","--max-samples","--target-ms","--trace","--trace-profile")
    val opts=mutableMapOf<String,String>()
    for(i in args.indices step 2) {
        val flag=args[i]
        if(flag !in flags) throw UsageError("Unknown option '$flag'")
        val value=args.getOrNull(i+1)
        if(value.isNullOrEmpty() || value.startsWith("--")) throw UsageError("Missing value for $flag")
        opts[flag]=value
    }
    fun number(flag:String,lower:Long,upper:Long):Long? {
        val value=opts[flag] ?: return null
        return value.toLongOrNull()?.takeIf { it in lower..upper }
            ?: throw UsageError("Invalid $flag '$value', expected an integer from $lower to $upper")
    }
    val path=opts["--workload"] ?: throw UsageError("Missing required --workload PATH")
    val engine=opts["--engine"] ?: "guillotine-kotlin"
    val policy=when(engine) {
        "guillotine-kotlin","guillotine-kotlin-nofusion" -> -1
        "guillotine-kotlin-tier0" -> 0
        "guillotine-kotlin-tier1" -> 1
        else -> throw UsageError("Invalid --engine '$engine', expected guillotine-kotlin, "+
            "guillotine-kotlin-nofusion, guillotine-kotlin-tier0 or guillotine-kotlin-tier1")
    }
    val fusion=engine!="guillotine-kotlin-nofusion"
    val mode=opts["--mode"] ?: "warm"
    if(mode!="warm" && mode!="cold") throw UsageError("Invalid --mode '$mode', expected cold or warm")
    fun sampleCount(flag:String)=number(flag,1,Int.MAX_VALUE.toLong())?.toInt()
    val iterations=sampleCount("--iterations")
    if(iterations!=null && ("--min-samples" in opts || "--max-samples" in opts)) {
        throw UsageError("--iterations cannot be combined with --min-samples or --max-samples")
    }
    val min=iterations ?: sampleCount("--min-samples") ?: 15
    val max=iterations ?: sampleCount("--max-samples") ?: 200
    if(min>max) throw UsageError("--min-samples $min exceeds --max-samples $max")
    val budget=number("--target-ms",0,Long.MAX_VALUE/1000000L) ?: 1500L
    val warmup=number("--warmup",0,Int.MAX_VALUE.toLong())?.toInt() ?: 20
    val trace=opts["--trace"]; val profile=opts["--trace-profile"]
    if(trace!=null && profile!=null) throw UsageError("--trace and --trace-profile are mutually exclusive")
    val work=File(path).bufferedReader().use { Workload(Json(it).document().obj()) }
    if(trace!=null) {
        val out=if(trace=="-") System.out.bufferedWriter() else File(trace).bufferedWriter()
        try {
            val traceTier=0
            val writer=StepWriter(out); val w=work.world(traceTier,fusionEnabled=fusion); w.observer=writer
            val result=sample(w,work.tx)
            out.write(json(mapOf("summary" to true,"engine" to engine,"execution_tier" to traceTier,"workload" to work.name,"success" to result.ok,
                "gas_used" to result.gas,"output_hex" to result.out.hex(),"steps" to writer.steps))); out.write("\n"); out.flush()
        } finally { if(trace!="-") out.close() }
        return true
    }
    val w=work.world(policy,fusionEnabled=fusion)
    val start=System.nanoTime()
    val ref=sample(w,work.tx)
    val preflight=System.nanoTime()-start
    val base=linkedMapOf<String,Any?>("engine" to engine,"mode" to mode,"workload" to work.name,"hardfork" to work.fork,
        "success" to ref.ok,"gas_used" to ref.gas)
    if(!ref.ok && profile==null) {
        base["status"]="failed"; base["reason"]=ref.reason ?: "execution failed"; base["output_bytes"]=ref.out.size
        println(json(base)); return false
    }
    val runs=warmup.coerceAtMost((500000000L/preflight.coerceAtLeast(1)).coerceAtLeast(1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    fun measure():Long {
        val machine=if(mode=="warm") w else work.world(policy,fusionEnabled=fusion)
        val t=System.nanoTime(); val r=sample(machine,work.tx); val dt=System.nanoTime()-t
        check(equivalent(r,ref)) { "measurement diverged from preflight" }
        return dt
    }
    if(profile!=null) {
        if(mode=="warm") repeat(runs) { measure() }
        val wall=measure()
        val counters=Profile(); val observed=work.world(policy,counters,fusion)
        if(mode=="warm") repeat(runs+1) { sample(observed,work.tx) }
        counters.pre.fill(0); observed.observer=counters
        val r=sample(observed,work.tx)
        check(equivalent(r,ref)) { "instrumented replay diverged" }
        val line=json(base+mapOf("schema_version" to 1,"wall_ns" to wall,"output_hex" to r.out.hex())+counters.fields())
        if(profile=="-") println(line) else File(profile).writeText(line+"\n")
        return true
    }
    repeat(runs) { measure() }
    val samples=ArrayList<Long>(); var elapsed=0L
    while(samples.size<max && (samples.size<min || elapsed<budget*1000000L)) {
        val dt=measure(); samples.add(dt); elapsed+=dt
    }
    val sorted=samples.sorted(); val n=sorted.size
    val median=(sorted[n/2].toDouble()+sorted[(n-1)/2])/2
    println(json(base+mapOf("status" to "ok","output_hex" to ref.out.hex(),"median_ns" to median,
        "mean_ns" to sorted.average(),"p95_ns" to sorted[(n*95+99)/100-1],"samples" to n,"min_ns" to sorted.first(),
        "max_ns" to sorted.last(),"p25_ns" to sorted[n/4],"p75_ns" to sorted[n*3/4],"warmup_runs" to runs,
        "sample_count" to n,"mgas_per_sec" to if(median==0.0) 0.0 else ref.gas*1000.0/median,"samples_ns" to samples)))
    return true
}
fun main(args:Array<String>) {
    try {
        if(!benchmark(args)) exitProcess(1)
    } catch(e:UsageError) {
        System.err.println(e.message)
        System.err.println("Usage\n  guillotine-kotlin-bench --workload PATH [--engine NAME] [--mode cold|warm]\n"+
            "    [--warmup N] [--iterations N | [--min-samples N] [--max-samples N]]\n"+
            "    [--target-ms N] [--trace PATH|- | --trace-profile PATH|-]")
        exitProcess(2)
    } catch(e:java.io.IOException) {
        System.err.println(e.message)
        exitProcess(2)
    }
}
