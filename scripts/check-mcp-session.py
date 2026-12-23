"""Run with python3 after mvn package. All writes target a disposable workspace."""
import itertools
import json
from pathlib import Path
import queue
import shutil
import subprocess
import tempfile
import threading
import time

root = Path(__file__).resolve().parents[1]
jar = root / "target/archcontext.jar"


def exercise(p, version):
    responses = queue.Queue()
    count = itertools.count(1)

    def read():
        for line in p.stdout:
            responses.put(json.loads(line))

    threading.Thread(target=read, daemon=True).start()

    def send(method, params):
        msg = dict(jsonrpc="2.0", method=method, params=params)
        if not method.startswith("notifications/"):
            msg["id"] = next(count)
        p.stdin.write(json.dumps(msg) + "\n")
        p.stdin.flush()
        return msg.get("id")

    def result(key):
        reply = responses.get(timeout=8)
        assert reply["id"] == key and "result" in reply, reply
        return reply["result"]

    def tool(name, error=False, /, **args):
        data = result(send("tools/call", dict(name=name, arguments=args)))
        text = data["content"][0]["text"]
        assert bool(data.get("isError")) == error, (name, text[:400])
        return text if error else json.loads(text)

    init = result(send("initialize", dict(protocolVersion=version, capabilities={},
                  clientInfo=dict(name="regression", version="1"))))
    print("requested", version, "negotiated", init["protocolVersion"])
    send("notifications/initialized", {})
    result(send("tools/list", {}))
    for _ in range(50):
        ids = {send("tools/call", dict(name="get_server_info", arguments={})) for _ in range(16)}
        while ids:
            reply = responses.get(timeout=5)
            ids.remove(reply["id"])
            assert not reply["result"].get("isError")
    for _ in range(30):
        if tool("get_server_info")["workspaceStatus"] == "ready":
            break
        time.sleep(0.2)
    assert tool("get_workspace_format")["formatVersion"] == "1.0"
    assert tool("get_exchange_compatibility")["ready"]
    xml = tool("export_archimate_model")["xml"]
    assert tool("validate_archimate_exchange", xml=xml)["valid"]
    assert tool("import_archimate_model", xml=xml)["metamodelVersion"] == "4"
    tool("validate_archimate_exchange", True, xml="<invalid/>")
    print("800 concurrent requests and follow-up OK")
    spec = dict(specId="SPEC-001")
    repo = dict(repositoryId="extra-api")
    component = dict(**repo, componentId="panel")
    tool("upsert_repository_component", **component, name="Panel", type="presentation", dryRun=False)
    tool("upsert_spec_affected_component", **spec, **component, role="read", dryRun=False)
    for check in ["validate_workspace", "validate_spec_repository_coverage", "validate_spec_consistency"]:
        warnings = str(tool(check, **({} if check=="validate_workspace" else spec))["warnings"])
        assert "outside affectedRepositories" in warnings and "unprojected" in warnings, warnings
    tool("add_spec_affected_repository", **repo, **spec)
    tool("upsert_spec_repository_change", True, **spec, **repo, role="read", summary="Read only", dryRun=True)
    written = tool("add_spec_affected_repository", **repo, **spec, dryRun=False)
    assert written.get("object") is None
    tool("upsert_spec_repository_change", **spec, **repo, role="read", summary="Read only", dryRun=False)
    tool("map_repository_component", **component, archimateType="ApplicationComponent", dryRun=False)
    ctx = tool("get_architecture_context_for_spec", **spec)
    ids = {e["name"]: e["id"] for e in ctx["elements"]}
    app, req = ids["Panel"], ids["FR-001"]
    batch = dict(elements=[dict(id="new", type="Goal", name="Goal")],
                 relationships=[dict(id="link", type="Realization", source=app, target=req)],
                 viewpoints=[dict(id="point", name="Trace", stakeholders=[], concerns=[],
                             elementTypes=["ApplicationComponent","Requirement"], relationshipTypes=["Realization"])],
                 views=[dict(id="trace", viewpoint="point", elements=[app,req], relationships=["link"])])
    assert not tool("upsert_architecture_model", **batch)["written"]
    assert not tool("get_architecture_context_for_spec", **spec)["relationships"]
    assert tool("upsert_architecture_model", **batch, dryRun=False)["written"]
    tool("map_repository_component", True, **component, archimateType="Goal", dryRun=False)
    tool("upsert_architecture_model", True, relationships=[dict(id="link", type="Realization",
         source="missing", target=req)], dryRun=False)
    assert tool("get_architecture_view", viewId="trace")["relationships"][0]["source"] == app
    assert "unprojected" not in str(tool("validate_workspace"))
    fmt = tool("get_workspace_format")
    tx = dict(expectedRevision=fmt["workspaceRevision"], transactionId="test-session",
              operations=[dict(operation="upsertElement", element=dict(id="new",type="Goal",name="Updated")),
                          dict(operation="upsertRequirement", specId="SPEC-001",
                               requirement=dict(id="FR-004",description="Test strict context"))])
    preview = tool("apply_workspace_changes", **tx)
    assert preview["status"] == "VALID" and tool("get_workspace_format")==fmt
    tx.update(dryRun=False, proposalHash=preview["proposalHash"])
    receipt = tool("apply_workspace_changes", **tx)
    assert receipt["status"]=="COMMITTED" and receipt==tool("apply_workspace_changes", **tx)
    confirmed = tool("get_workspace_format")
    assert receipt["workspaceRevision"] == confirmed["workspaceRevision"] == confirmed["indexRevision"]
    brief = tool("get_task_context", **spec, requirementIds=["FR-004"], task="analysis",
                 budgetMode="strict", tokenBudget=1200, includeEvidence=False)
    assert brief["estimatedTokens"]<=1200 and not brief["budgetExceeded"]
    assert "governance" in brief and "FR-004" in str(brief["elements"])
    print("strict context", brief["estimatedTokens"], brief.get("status","OK"))
    print("scope, mappings, warnings, dry run and atomic validation OK")


for version in ("2024-11-05", "2025-03-26"):
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)/".archcontext"
        shutil.copytree(root/"examples/sample-workspace/.archcontext", folder)
        with (folder/"repositories.yaml").open("a") as out:
            out.write("\n  - {id: extra-api, name: Extra, type: backend, language: java, path: ../extra}\n")
        subprocess.run(["java","-jar",jar,"import","--root",tmp],check=True)
        with subprocess.Popen(["java","-jar",jar,"mcp","--root",tmp],
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as server:
            try:
                exercise(server, version)
            finally:
                server.terminate()
