"""Offline integration test. Pass a native Mihomo executable and TEST_SH."""
import http.server, json, os, subprocess, sys, tempfile, threading, time
from pathlib import Path
from urllib.request import Request, build_opener, ProxyHandler
from urllib.parse import quote
from urllib.error import HTTPError
import socket

root = Path(__file__).resolve().parents[1]
core = Path(sys.argv[1]).resolve()
opener = build_opener(ProxyHandler({}))
class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        time.sleep(.025)
        self.send_response(204)
        self.end_headers()
    do_HEAD = do_GET
    def log_message(self, *args):
        pass

server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
threading.Thread(target=server.serve_forever, daemon=True).start()
target = "http://127.0.0.1:%s/test" % server.server_port
with socket.socket() as sock:
    sock.bind(("127.0.0.1", 0))
    api = "127.0.0.1:%s" % sock.getsockname()[1]

def call(path, node=None):
    req = Request("http://" + api + path, method="GET" if node is None else "PUT",
                  data=None if node is None else json.dumps({"name":node}).encode(),
                  headers={"Content-Type": "application/json"})
    with opener.open(req, timeout=5) as response:
        return json.loads(response.read() or b"{}")

with tempfile.TemporaryDirectory() as folder:
    work = Path(folder)
    config = work / "config.yaml"
    node = "[2] 香港 + A"
    config.write_text(f"""external-controller: {api}
mode: rule
profile:
  store-selected: true
# >>> AGH_PROXY_SUBS_BEGIN >>>
A: &A
  use:
    - "sub-1"
    - "sub-2"
proxy-providers:
  sub-1:
    type: file
    path: ./a.yaml
  sub-2:
    type: file
    path: ./b.yaml
# <<< AGH_PROXY_SUBS_END <<<
proxy-groups:
  - name: 手动节点
    type: select
    <<: *A
rules:
  - MATCH,手动节点
""", encoding="utf8")
    for name, member in (("a", "Node A"), ("b", node)):
        (work / (name+".yaml")).write_text(json.dumps({"proxies":[{"name":member,"type":"direct"}]}))
    body = (root/"module/system/bin/aghbox").read_text(encoding="utf8")
    prepare = body[body.index("prepare_selection()"):body.index("start_mihomo()")]
    script = """RUN_DIR=. CONFIG_YAML=config.yaml
agh_validate_profile() { return 0; }
log() { echo "$@"; }
""" + prepare + "\nprepare_selection\nprepare_selection\n"
    if os.name == "nt": script = "chmod() { :; }\n" + script
    subprocess.run([os.environ.get("TEST_SH","sh")], input=script.encode(), cwd=work, check=True)
    raw = config.read_text(encoding="utf8")
    assert raw.count("name: 自动选择") == 1
    config.write_text(raw.replace("https://www.gstatic.com/generate_204",target), encoding="utf8")
    manual = "/proxies/"+quote("手动节点")
    auto = "/proxies/"+quote("自动选择")
    q = "?timeout=3000&url="+quote(target,safe="")
    for attempt in range(2):
        start = time.monotonic()
        proc = subprocess.Popen([core,"-d",work], cwd=work, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        try:
            for _ in range(150):
                if proc.poll() is not None: raise RuntimeError(proc.stdout.read())
                try:
                    group = call(manual)
                    break
                except OSError: time.sleep(.02)
            else: raise RuntimeError("API unavailable")
            print("loopback API ready ms",round((time.monotonic()-start)*1000), group["all"],group["now"])
            assert node in group["all"] and "自动选择" in group["all"]
            if attempt: assert group["now"] == node
            path = quote(node, safe="")
            try: print("old", call("/proxies/"+path+"/delay"+q))
            except HTTPError as ex: print("old endpoint HTTP",ex.code)
            response=call("/providers/proxies/sub-2/"+path+"/healthcheck"+q)
            print("provider",response)
            assert response["delay"]>0
            call(manual,"自动选择")
            ag = call(auto)
            print("auto",ag["type"],ag["now"])
            assert call(manual)["now"]=="自动选择" and ag["now"] in ["Node A", node]
            call(manual,node)
            assert call(manual)["now"]==node
            time.sleep(.2)
        finally:
            proc.terminate()
            proc.wait(timeout=5)
server.shutdown()
