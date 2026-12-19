#!/usr/bin/env python3
"""End-to-end checks of the Samba components against a running Ophiron Web Studio and an SMB share: the package is
installed, then jobs put, list, read the properties of, get and delete files on the share. See studio.py for the
studio's settings; besides:

    SMB_HOST, SMB_SHARE, SMB_DOMAIN, SMB_USER, SMB_PASSWORD   the share (reachable from the Job Engine)
    OPHIRON_FILES   a folder the Job Engine reads and writes and this machine sees at the same path (default /tmp/tlx)

    python3 checks/samba.py <ophiron-samba-x.y.z.tcp>
"""
import hashlib
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import studio as s  # noqa: E402

FILES = os.environ.get("OPHIRON_FILES") or os.environ.get("TALAXIA_FILES", "/tmp/tlx")
SMB = {k: os.environ[k] for k in ("SMB_HOST", "SMB_SHARE", "SMB_USER", "SMB_PASSWORD")}
DOMAIN = os.environ.get("SMB_DOMAIN", "WORKGROUP")
q = json.dumps


def main(tcp):
    s.sign_in()
    p = s.install(tcp)
    s.check(len(p["components"]) == 6, f"installed {p['id']} {p['version']}: {', '.join(p['components'])}")
    cat = s.catalog()
    s.check(not any("File Transfert" in cat[c].get("longName", "") for c in p["components"]),
            "descriptions: " + "; ".join(c + ": " + cat[c].get("longName", "") for c in p["components"]))
    v = lambda t: cat[t]["version"]  # noqa: E731
    pid = s.project()
    n = str(int(time.time()))
    d = os.path.join(FILES, "samba-check-" + n)
    os.makedirs(d, exist_ok=True)
    os.chmod(d, 0o777)
    body = ("Ophiron Samba check " + n + "\n") * 1000
    local = os.path.join(d, "report.txt")
    with open(local, "w") as f:
        f.write(body)
    md5 = hashlib.md5(body.encode()).hexdigest()
    remote_dir = "ophiron-check-" + n
    own = {"HOST": q(SMB["SMB_HOST"]), "DOMAIN": q(DOMAIN), "USERNAME": q(SMB["SMB_USER"]), "PASSWORD": {"secret": None, "value": SMB["SMB_PASSWORD"]}}
    share = {"SHAREDIR": q(SMB["SMB_SHARE"])}
    java = lambda id_, code: s.comp(id_, "tJava", v("tJava"), {"CODE": code})  # noqa: E731
    props = [{"name": c, "type": t, "nullable": True} for c, t in (("abs_path", "String"), ("dirname", "String"), ("basename", "String"),
             ("mode_string", "String"), ("size", "Long"), ("mtime", "Long"), ("mtime_string", "String"), ("md5", "String"))]

    # 1. its own settings: put (making the folder), properties with MD5, get, delete
    j = s.job(pid, f"samba_put_get_{n}", [
        s.comp("tSambaPut_1", "tSambaPut", v("tSambaPut"), dict(own, **share, LOCALFILE=q(local), REMOTEFILE=q(remote_dir + "/in/report.txt"), CREATE_DIRECTORY="true")),
        s.comp("tSambaFileProperties_1", "tSambaFileProperties", v("tSambaFileProperties"), dict(own, **share, REMOTEFILE=q(remote_dir + "/in/report.txt"), MD5="true"), {"FLOW": props}),
        s.comp("tLogRow_1", "tLogRow", v("tLogRow"), {"BASIC_MODE": "true", "FIELDSEPARATOR": '"|"'}, {"FLOW": props}),
        s.comp("tSambaGet_1", "tSambaGet", v("tSambaGet"), dict(own, **share, REMOTEFILE=q(remote_dir + "/in/report.txt"), LOCALFILE=q(os.path.join(d, "back/report.txt")), CREATE_DIRECTORY="true")),
        java("tJava_1", 'System.out.println("PUT=" + globalMap.get("tSambaPut_1_REMOTEFILEPATH") + " GET=" + globalMap.get("tSambaGet_1_LOCALFILEPATH"));')],
        [s.trigger("OnSubjobOk1", "SUBJOB_OK", "tSambaPut_1", "tSambaFileProperties_1"), s.flow("row1", "tSambaFileProperties_1", "tLogRow_1"),
         s.trigger("OnSubjobOk2", "SUBJOB_OK", "tSambaFileProperties_1", "tSambaGet_1"), s.trigger("OnSubjobOk3", "SUBJOB_OK", "tSambaGet_1", "tJava_1")])
    status, lines, log = s.run(j["id"])
    url = f"smb://{SMB['SMB_HOST']}/{SMB['SMB_SHARE']}/{remote_dir}/in/report.txt"
    s.check(status == "SUCCEEDED", f"put, properties, get: {status}" + ("" if status == "SUCCEEDED" else "\n" + "\n".join(l for l in log.splitlines() if "ERROR" in l or "Exception" in l)[:3000]))
    prop = next((l for l in lines if l.startswith(url)), "")
    cells = prop.split("|")
    s.check(len(cells) == 8 and cells[2] == "report.txt" and cells[4] == str(len(body)) and cells[7] == md5, f"properties: size and MD5 of the file put: {prop}")
    back = os.path.join(d, "back/report.txt")
    s.check(os.path.isfile(back) and open(back).read() == body, "the file got back is the file put")
    s.check(f"PUT={url} GET={back}" in lines, f"global variables: {[l for l in lines if l.startswith('PUT=')]}")

    # 2. a connection shared by the others: put two more, list the folder (iterating), delete what was listed
    conn = {"USE_EXISTING_CONNECTION": "true", "CONNECTION": "tSambaConnection_1"}
    j = s.job(pid, f"samba_connection_list_{n}", [
        s.comp("tSambaConnection_1", "tSambaConnection", v("tSambaConnection"), dict(own)),
        s.comp("tSambaPut_1", "tSambaPut", v("tSambaPut"), dict(conn, **share, LOCALFILE=q(local), REMOTEFILE=q(remote_dir + "/in/b.txt"))),
        s.comp("tSambaPut_2", "tSambaPut", v("tSambaPut"), dict(conn, **share, LOCALFILE=q(local), REMOTEFILE=q(remote_dir + "/in/c.csv"))),
        s.comp("tSambaList_1", "tSambaList", v("tSambaList"), dict(conn, REMOTEDIRECTORY=q(SMB["SMB_SHARE"] + "/" + remote_dir + "/in"),
                                                                   FILES=[{"FILEMASK": '"*.txt"'}], ORDER_BY_FILENAME="true", ORDER_BY_NOTHING="false")),
        java("tJava_1", 'System.out.println("LISTED=" + ((String)globalMap.get("tSambaList_1_CURRENT_FILE")));'),
        s.comp("tSambaDelete_1", "tSambaDelete", v("tSambaDelete"), dict(conn, **share, REMOTEFILE=q(remote_dir + "/in/") + ' + ((String)globalMap.get("tSambaList_1_CURRENT_FILE"))', DIE_ON_ERROR="true")),
        java("tJava_2", 'System.out.println("FILES=" + globalMap.get("tSambaList_1_NB_FILE"));')],
        [s.trigger("OnSubjobOk1", "SUBJOB_OK", "tSambaConnection_1", "tSambaPut_1"), s.trigger("OnSubjobOk2", "SUBJOB_OK", "tSambaPut_1", "tSambaPut_2"),
         s.trigger("OnSubjobOk3", "SUBJOB_OK", "tSambaPut_2", "tSambaList_1"),
         {"name": "iterate1", "type": "ITERATE", "active": True, "source": "tSambaList_1", "target": "tJava_1", "connector": "ITERATE"},
         s.trigger("OnComponentOk1", "COMPONENT_OK", "tJava_1", "tSambaDelete_1"), s.trigger("OnSubjobOk4", "SUBJOB_OK", "tSambaList_1", "tJava_2")])
    status, lines, log = s.run(j["id"])
    s.check(status == "SUCCEEDED", f"connection, put, list, delete: {status}" + ("" if status == "SUCCEEDED" else "\n" + "\n".join(l for l in log.splitlines() if "ERROR" in l or "Exception" in l)[:3000]))
    s.check(lines[:3] == ["LISTED=b.txt", "LISTED=report.txt", "FILES=2"], f"listed *.txt by name, deleted each: {lines}")

    # 3. what is left: c.csv only; a wrong password stops the job with the server's answer
    j = s.job(pid, f"samba_left_{n}", [
        s.comp("tSambaList_1", "tSambaList", v("tSambaList"), dict(own, REMOTEDIRECTORY=q(SMB["SMB_SHARE"] + "/" + remote_dir + "/in"), FILES=[{"FILEMASK": '"*"'}])),
        java("tJava_1", 'System.out.println("LEFT=" + ((String)globalMap.get("tSambaList_1_CURRENT_FILE")));'),
        s.comp("tSambaDelete_1", "tSambaDelete", v("tSambaDelete"), dict(own, **share, REMOTEFILE=q(remote_dir + "/in/c.csv"), DIE_ON_ERROR="true")),
        s.comp("tSambaDelete_2", "tSambaDelete", v("tSambaDelete"), dict(own, **share, REMOTEFILE=q(remote_dir + "/in/"), DIE_ON_ERROR="true")),
        s.comp("tSambaDelete_3", "tSambaDelete", v("tSambaDelete"), dict(own, **share, REMOTEFILE=q(remote_dir + "/"), DIE_ON_ERROR="true"))],
        [{"name": "iterate1", "type": "ITERATE", "active": True, "source": "tSambaList_1", "target": "tJava_1", "connector": "ITERATE"},
         s.trigger("OnSubjobOk1", "SUBJOB_OK", "tSambaList_1", "tSambaDelete_1"), s.trigger("OnSubjobOk2", "SUBJOB_OK", "tSambaDelete_1", "tSambaDelete_2"),
         s.trigger("OnSubjobOk3", "SUBJOB_OK", "tSambaDelete_2", "tSambaDelete_3")])
    status, lines, log = s.run(j["id"])
    s.check(status == "SUCCEEDED" and lines == ["LEFT=c.csv"], f"left on the share, then cleaned up: {status} {lines}")

    # 4. an existing remote file: replaced (Overwrite on, the default), or the component stops (off)
    other = os.path.join(d, "other.txt")
    with open(other, "w") as f:
        f.write("second version\n")
    target = remote_dir + "-overwrite.txt"
    def put(tag, src, **extra):
        j = s.job(pid, f"samba_overwrite_{tag}_{n}", [
            s.comp("tSambaPut_1", "tSambaPut", v("tSambaPut"), dict(own, **share, LOCALFILE=q(src), REMOTEFILE=q(target), **extra)),
            s.comp("tSambaFileProperties_1", "tSambaFileProperties", v("tSambaFileProperties"), dict(own, **share, REMOTEFILE=q(target)), {"FLOW": props[:7]}),
            s.comp("tLogRow_1", "tLogRow", v("tLogRow"), {"BASIC_MODE": "true", "FIELDSEPARATOR": '"|"'}, {"FLOW": props[:7]})],
            [s.trigger("OnSubjobOk1", "SUBJOB_OK", "tSambaPut_1", "tSambaFileProperties_1"), s.flow("row1", "tSambaFileProperties_1", "tLogRow_1")])
        return s.run(j["id"])
    put("first", local)
    status, lines, _ = put("default", other)
    s.check(status == "SUCCEEDED" and lines and lines[0].split("|")[4] == "15", f"Overwrite on (the default): replaced: {lines}")
    status, _, log = put("off", local, OVERWRITE="false")
    s.check(status == "FAILED" and "The remote file exists already (Overwrite is off)" in log, "Overwrite off: the component stops")
    j = s.job(pid, f"samba_overwrite_clean_{n}", [s.comp("tSambaDelete_1", "tSambaDelete", v("tSambaDelete"), dict(own, **share, REMOTEFILE=q(target), DIE_ON_ERROR="true"))], [])
    s.check(s.run(j["id"])[0] == "SUCCEEDED", "cleaned up")

    bad = dict(own, PASSWORD={"secret": None, "value": "wrong-password"})
    j = s.job(pid, f"samba_wrong_password_{n}", [
        s.comp("tSambaPut_1", "tSambaPut", v("tSambaPut"), dict(bad, **share, LOCALFILE=q(local), REMOTEFILE=q(remote_dir + "-x.txt")))], [])
    status, _, log = s.run(j["id"])
    s.check(status == "FAILED" and "Logon failure" in log, "a wrong password stops the job (Logon failure)")

    print(f"\n{len(s.failed)} failed" if s.failed else "\nall checks passed")
    return 1 if s.failed else 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
