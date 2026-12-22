"""A small client of Ophiron Web Studio's API for the component checks: signs in, installs a package, makes jobs,
runs them and reads their logs.

    OPHIRON_URL       the studio (default http://localhost:8080)
    OPHIRON_WEB_URL   where its web app is, when not at OPHIRON_URL (a development server)
    OPHIRON_USER      an administrator (default admin)
    OPHIRON_PASSWORD  its password
    OPHIRON_PROJECT   the project the check jobs go in (default "Component checks", made when missing)
    OPHIRON_CODE      the authenticator app's code, when the admin user has two-step sign-in (else it is asked for)

The checks also read the old names (TALAXIA_URL, TALAXIA_PASSWORD, ..., TALAXIA_FILES) until 202712-GA.
"""
import http.cookiejar
import json
import os
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

URL = os.environ.get("OPHIRON_URL") or os.environ.get("TALAXIA_URL", "http://localhost:8080")
_jar = http.cookiejar.CookieJar()
_open = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(_jar))


def _xsrf():
    x = [c.value for c in _jar if c.name == "XSRF-TOKEN"]
    return urllib.parse.unquote(x[0]) if x else ""


def call(method, path, body=None):
    r = urllib.request.Request(URL + path, method=method, data=json.dumps(body).encode() if body is not None else None,
                               headers={"Content-Type": "application/json", "X-XSRF-TOKEN": _xsrf()})
    try:
        with _open.open(r) as f:
            t = f.read()
            return json.loads(t) if t else None
    except urllib.error.HTTPError as e:
        raw = e.read() or b"{}"
        try:
            return {"httpError": e.code, "body": json.loads(raw)}
        except ValueError:
            return {"httpError": e.code, "body": raw.decode("utf-8", "replace")}


def sign_in():
    call("GET", "/api/auth/csrf")
    r = call("POST", "/api/auth/login", {"username": os.environ.get("OPHIRON_USER") or os.environ.get("TALAXIA_USER", "admin"), "password": (os.environ.get("OPHIRON_PASSWORD") or os.environ["TALAXIA_PASSWORD"])})
    assert r is None or "httpError" not in r, r
    # two-step sign-in (studio 0.64.0): the authenticator app's code, from OPHIRON_CODE or asked for
    if isinstance(r, dict) and r.get("next") == "code":
        code = os.environ.get("OPHIRON_CODE") or input("Code from the authenticator app: ")
        r = call("POST", "/api/auth/two-step/code", {"code": code.replace(" ", "").strip()})
        assert r is None or "httpError" not in r, r
    call("GET", "/api/auth/csrf")


def install(tcp):
    """Adds the package, as an administrator does in the Ops Center (Components)."""
    boundary = uuid.uuid4().hex
    data = open(tcp, "rb").read()
    body = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{os.path.basename(tcp)}\"\r\n"
            f"Content-Type: application/zip\r\n\r\n").encode() + data + f"\r\n--{boundary}--\r\n".encode()
    r = urllib.request.Request(URL + "/api/admin/component-packages", method="POST", data=body,
                               headers={"Content-Type": f"multipart/form-data; boundary={boundary}", "X-XSRF-TOKEN": _xsrf()})
    with _open.open(r) as f:
        return json.loads(f.read())


def project():
    want = os.environ.get("OPHIRON_PROJECT") or os.environ.get("TALAXIA_PROJECT", "Component checks")
    found = next((p for p in call("GET", "/api/projects") if p["name"] == want), None)
    if found is None:
        found = call("POST", "/api/admin/projects", {"name": want, "description": "Checks of ophiron-components"})
        assert "httpError" not in found, found
    return found["id"]


def catalog():
    """Every component's spec: the studio's own (its web app's catalog) and those of the installed packages."""
    web = os.environ.get("OPHIRON_WEB_URL") or os.environ.get("TALAXIA_WEB_URL", URL)
    with _open.open(web + "/catalog/components.json") as f:
        specs = json.loads(f.read())
    specs.update(call("GET", "/api/components/catalog")["specs"])
    return specs


def comp(id_, type_, version, params, schemas=None):
    return {"id": id_, "type": type_, "componentVersion": version, "active": True, "schemas": schemas or {}, "params": params}


def flow(name, source, target):
    return {"name": name, "type": "FLOW", "active": True, "source": source, "target": target, "connector": "FLOW"}


def trigger(name, kind, source, target):
    return {"name": name, "type": kind, "active": True, "source": source, "target": target, "connector": kind}


def job(project_id, name, components, connections, contexts=None):
    """A job saved in the project's checks folder (a new version of the job of that name when there is one)."""
    items = call("GET", f"/api/projects/{project_id}/items")
    it = next((i for i in items if i["type"] == "job" and i["name"] == name), None) if isinstance(items, list) else None
    if it is None:
        it = call("POST", f"/api/projects/{project_id}/items", {"type": "job", "name": name, "folder": "checks"})
    assert "httpError" not in it, it
    doc = call("GET", "/api/items/" + it["id"])
    doc["content"].update(components=components, connections=connections,
                          layout={"components": {c["id"]: {"x": 100 + 200 * k, "y": 100} for k, c in enumerate(components)}})
    if contexts:
        doc["content"]["contexts"] = contexts
    call("POST", f"/api/items/{it['id']}/lock")
    r = call("PUT", f"/api/items/{it['id']}", {"document": doc, "comment": "component check"})
    call("DELETE", f"/api/items/{it['id']}/lock")
    assert "httpError" not in r, r
    return r["document"]


def run(job_id, timeout=300):
    """Runs the job; its status and the lines it printed (tLogRow, System.out)."""
    r = call("POST", f"/api/items/{job_id}/runs", {"context": "Default", "values": {}, "logLevel": "INFO"})
    assert "httpError" not in r, r
    t0 = time.time()
    while True:
        s = call("GET", f"/api/runs/{r['id']}")
        if s["status"] in ("SUCCEEDED", "FAILED", "CANCELLED", "LOST"):
            break
        if time.time() - t0 > timeout:
            call("POST", f"/api/runs/{r['id']}/cancel")
            timeout = 1e9
        time.sleep(1)
    log = call("GET", f"/api/runs/{r['id']}/log?from=0")["text"]
    out = [line.split("[OUT  ] [job] ", 1)[1].rstrip() for line in log.splitlines() if "[OUT  ] [job] " in line]
    return s["status"], out, log


failed = []


def check(ok, what):
    print(("ok    " if ok else "FAIL  ") + what)
    if not ok:
        failed.append(what)
