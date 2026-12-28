"""Verify both canonical trace modes against a hand-calculated nested CALL."""
import json
from pathlib import Path
import subprocess
import tempfile

with tempfile.TemporaryDirectory() as tmp:
    directory = Path(tmp)
    caller = "0x" + "11"*20
    contract = "0x" + "cc"*20
    child = "0x1234"
    workload = {"name": 'call "trace"', "hardfork":"OSAKA","block":{"gas_limit": "0x1000000", "chain_id":1},
        "accounts":[{"address":caller,"balance":"0x100","nonce":0},{"address":contract,"nonce":1,
            "code":"0x5f5f5f5f5f61123461fffff15000"},{"address":child,"nonce":1,"code":"0x600260030100"}],
        "tx":{"caller":caller,"to":contract,"gas_limit":1000000,"gas_price":0,"input":"0x"}}
    path = directory / "input.json"
    path.write_text(json.dumps(workload))
    cmd = ["./guillotine-kotlin-bench","--workload",str(path),"--warmup","1"]
    for flags, expected in [
        (["--trcae", "-"], ["--trcae"]),
        (["--trace"], ["Missing value", "--trace"]),
        (["--mode", "cool"], ["--mode", "cool", "cold or warm"]),
        (["--engine", "other"], ["--engine", "other", "guillotine-kotlin"]),
        (["--iterations", "2", "--min-samples", "bad"], ["--iterations cannot be combined", "--min-samples"]),
        (["--max-samples", "5", "--iterations", "2"], ["--iterations cannot be combined", "--max-samples"]),
        (["--iterations", "2O"], ["--iterations", "2O"]),
        (["--warmup", "-1"], ["--warmup", "-1"]),
        (["--target-ms", "9223372036855"], ["--target-ms", "9223372036855"]),
        (["--min-samples", "20", "--max-samples", "5"], ["--min-samples 20", "--max-samples 5"]),
        (["--trace", "-", "--trace-profile", "-"], ["--trace and --trace-profile", "mutually exclusive"]),
    ]:
        result = subprocess.run(cmd + flags, text=True, capture_output=True)
        assert result.returncode == 2 and not result.stdout, result
        assert all(s in result.stderr.splitlines()[0] for s in expected), result.stderr
        assert "guillotine-kotlin-bench --workload" in result.stderr
        assert "Exception" not in result.stderr and "\tat " not in result.stderr

    missing = directory / "missing.json"
    result = subprocess.run([cmd[0], "--workload", missing], text=True, capture_output=True)
    assert result.returncode == 2 and not result.stdout and str(missing) in result.stderr, result
    assert "Exception" not in result.stderr and "\tat " not in result.stderr

    def run(*args):
        return subprocess.check_output(cmd + list(args),text=True)
    assert json.loads(run("--iterations", "2"))["sample_count"] == 2
    records = [json.loads(s) for s in run("--trace","-").splitlines()]
    steps, summary = records[:-1], records[-1]
    assert [s["step"] for s in steps] == list(range(len(steps)))
    assert [s["opName"] for s in steps] == ["PUSH0"]*5 + ["PUSH2","PUSH2","CALL","PUSH1","PUSH1","ADD","STOP","POP","STOP"]
    assert [s["pc"] for s in steps] == [0,1,2,3,4,5,8,11,0,2,4,5,12,13]
    assert steps[0]["gas"] == 979000 and steps[7]["gas"] == 978984
    assert steps[8]["gas"] == 65535 and steps[10]["stack"] == ["0x2","0x3"]
    assert steps[11]["depth"]==2 and steps[11]["stack"]==["0x5"]
    assert steps[12]["depth"]==1 and steps[12]["stack"]==["0x1"]
    assert summary["steps"]==14 and summary["success"] and summary["gas_used"]==23627
    assert summary["output_hex"]=="0x" and summary["workload"]==workload["name"]
    for suffix in ("","-nofusion","-tier0","-tier1"):
        engine = "guillotine-kotlin"+suffix
        *observed, end = [json.loads(line) for line in run("--engine",engine,"--trace","-").splitlines()]
        assert observed == steps and end["engine"] == engine
        assert end["execution_tier"] == 0 and {s["tier"] for s in observed} == {end["execution_tier"]}
    for mode in ("cold","warm"):
        output = directory / "profile.json"
        assert run("--engine","guillotine-kotlin-tier1","--mode",mode,"--trace-profile",str(output))==""
        p=json.loads(output.read_text())
        assert p["schema_version"]==1 and p["mode"]==mode and p["success"]
        assert p["wall_ns"]>0 and p["gas_used"]==summary["gas_used"]
        assert p["tier1_ops"]==p["total_evm_ops"]==14 and p["tier0_ops"]==0
        # 13 instruction dispatches plus three Tier 1 block entries that follow no JUMPDEST:
        # the caller's first block, its block after CALL, and the child's only block.
        assert p["total_dispatches"]==16 and p["call_count"]==1
        assert ["PUSH_ADD",1] in p["top_fusions"] and ["PUSH1,PUSH1,ADD",1] in p["top_trigrams"]
        assert not any("CALL,PUSH1" in tri for tri,_ in p["top_trigrams"])
    nofusion=json.loads(run("--engine","guillotine-kotlin-nofusion","--mode","warm","--warmup","15","--trace-profile","-"))
    assert nofusion["total_evm_ops"]==14 and nofusion["total_dispatches"]==17 and nofusion["top_fusions"]==[]
    print("Canonical step trace and cold/warm profile checks passed")
