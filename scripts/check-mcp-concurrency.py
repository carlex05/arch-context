"""Exercise independent stdio servers on a disposable fixture, never the active workspace."""
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
from itertools import count
from pathlib import Path
import json
import queue
import shutil
import subprocess
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "target/archcontext.jar"


class Client:
    def __init__(self, path, stack):
        self.p = stack.enter_context(subprocess.Popen(
            ["java", "-Xmx192m", "-XX:ActiveProcessorCount=2", "-jar", JAR, "mcp", "--root", path],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True))
        stack.callback(self.p.kill)
        self.ids = count(1)
        self.responses = queue.Queue()
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        for line in self.p.stdout:
            self.responses.put(json.loads(line))

    def rpc(self, method, **params):
        msg = dict(jsonrpc="2.0", method=method, params=params)
        if not method.startswith("notifications/"):
            msg["id"] = next(self.ids)
        self.p.stdin.write(json.dumps(msg)+"\n")
        self.p.stdin.flush()
        if "id" in msg:
            response = self.responses.get(timeout=30)
            assert response["id"] == msg["id"], response
            return response["result"]

    def call(self, name, **args):
        r = self.rpc("tools/call", name=name, arguments=args)
        text = r["content"][0]["text"]
        if r.get("isError"):
            if text.startswith("REVISION_CONFLICT"):
                return dict(status="CONFLICT")
            raise RuntimeError(text)
        result = json.loads(text)
        if args.get("budgetMode") == "strict":
            assert len(text.encode()) <= args["tokenBudget"]*3
            assert result["estimatedTokens"] == (len(text.encode())+2)//3
        return result

    def start(self):
        self.rpc("initialize", protocolVersion="2025-03-26", capabilities={},
                 clientInfo=dict(name="parallel-test", version="1"))
        self.rpc("notifications/initialized")
        for _ in range(250):
            status = self.call("get_server_info")["workspaceStatus"]
            if status == "ready":
                return
            assert status == "starting", status
            time.sleep(.1)
        raise TimeoutError("MCP startup")


def exercise(clients, pool, mixed):
    n = len(clients)
    totals = Counter()
    latency = []
    barrier = threading.Barrier(n, timeout=30)

    def invoke(i):
        c = clients[i]
        barrier.wait()
        start = time.monotonic()
        slot = (turn*n+i) % 10
        if not mixed or slot < 6:
            brief = c.call("get_task_context", task="analysis", specId="SPEC-001",
                           requirementIds=["FR-001"], budgetMode="strict", tokenBudget=1200,
                           detail="overview", perspective="business-to-technical")
            assert brief.get("elements"), brief
            state = "READ"
        elif slot == 6:
            assert not c.call("validate_workspace")["errors"]
            state = "VALIDATE"
        else:
            key = f"synthetic-{n}-{turn}-{i}"
            tx = dict(expectedRevision=rev, transactionId=key, dryRun=slot == 7,
                      operations=[dict(operation="upsertElement",
                                       element=dict(id=key, type="Goal", name=key))])
            state = c.call("apply_workspace_changes", **tx)["status"]
            if state == "CONFLICT":
                # Only this test owns the unique ID. Revalidate a fresh proposal.
                tx.update(expectedRevision=c.call("get_workspace_format")["workspaceRevision"], dryRun=True)
                preview = c.call("apply_workspace_changes", **tx)
                assert preview["status"] == "VALID"
                if slot != 7:
                    tx.update(dryRun=False, proposalHash=preview["proposalHash"])
                    assert c.call("apply_workspace_changes", **tx)["status"] == "COMMITTED"
                state = "REPLANNED"
            if slot != 7:
                assert c.call("get_architecture_element_context", elementId=key)["elements"][0]["id"] == key
        return state, time.monotonic()-start

    for turn in range(20):
        rev = clients[0].call("get_workspace_format")["workspaceRevision"]
        for state, seconds in pool.map(invoke, range(n)):
            totals[state] += 1
            latency.append(seconds)
    print(n, "mixed" if mixed else "read-only", dict(totals),
          "p95 ms", round(sorted(latency)[int(len(latency)*.95)-1]*1000), flush=True)


with tempfile.TemporaryDirectory() as tmp, ExitStack() as stack:
    shutil.copytree(ROOT/"examples/sample-workspace/.archcontext", Path(tmp)/".archcontext")
    subprocess.run(["java", "-jar", JAR, "import", "--root", tmp], check=True)
    clients = [Client(tmp, stack) for _ in range(10)]
    print("PIDs", [c.p.pid for c in clients], flush=True)
    with ThreadPoolExecutor(10) as pool:
        list(pool.map(Client.start, clients))
        # A scoped revision must be reusable in independent JVMs.
        def revision(c):
            return c.call("get_task_context", task="analysis", specId="SPEC-001",
                          requirementIds=["FR-001"], detail="overview", budgetMode="strict",
                          governanceMode="paged", tokenBudget=1200)["revision"]
        assert len(set(pool.map(revision, clients))) == 1
        for size in (2, 3, 5, 10):
            for mixed in (False, True):
                exercise(clients[:size], pool, mixed)
