#!/usr/bin/env python3
"""End-to-end checks of the Parquet components against a running Ophiron Web Studio: the package is installed, then
jobs write and read Parquet files on its Job Engine. See studio.py for the settings; besides:

    OPHIRON_FILES   a folder the Job Engine writes in and this machine reads (default /tmp/tlx); it must be in the
                    studio's ophiron.files.roots for Read columns from file
    PARQUET_CHECK_CLOUDS   the cloud Locations to check too, against stand-ins the Job Engine reaches: s3,gcs,adls
                    (default none). Each needs the bucket or container ophiron-test:
                      s3    moto_server -p 9020 (keys test/test)                    PARQUET_CHECK_S3: another endpoint
                      gcs   gcp-storage-emulator start --port 9023 --in-memory      PARQUET_CHECK_GCS
                            (signs in with a service-account key made here, its token from a stand-in this script serves)
                      adls  azurite-blob --blobPort 10000 --inMemoryPersistence     PARQUET_CHECK_AZURE
                    (the parquet project's CloudTest makes the buckets and the container when it runs)

    python3 checks/parquet.py <ophiron-parquet-x.y.z.tcp>

With pyarrow installed, the files written are also read by pyarrow (an independent reader).
"""
import http.server
import json
import os
import shutil
import subprocess
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import studio as s  # noqa: E402

FILES = os.environ.get("OPHIRON_FILES") or os.environ.get("TALAXIA_FILES", "/tmp/tlx")
HERE = os.path.dirname(os.path.abspath(__file__))


def main(tcp):
    s.sign_in()
    p = s.install(tcp)
    s.check(set(p["components"]) == {"tFileInputParquet", "tFileOutputParquet"}, f"installed {p['id']} {p['version']}")
    cat = s.catalog()
    vi, vo = cat["tFileInputParquet"]["version"], cat["tFileOutputParquet"]["version"]
    ff, lr, tj = (cat[t]["version"] for t in ("tFixedFlowInput", "tLogRow", "tJava"))
    pid = s.project()
    n = str(int(time.time()))
    d = os.path.join(FILES, "parquet-check-" + n)
    os.makedirs(d, exist_ok=True)
    os.chmod(d, 0o777)

    cols = [{"name": "id", "type": "Integer"}, {"name": "name", "type": "String"},
            {"name": "amount", "type": "BigDecimal", "length": 10, "precision": 2},
            {"name": "big", "type": "BigDecimal", "length": 30, "precision": 4},
            {"name": "day", "type": "Date", "pattern": '"yyyy-MM-dd"'},
            {"name": "at", "type": "Date", "pattern": '"yyyy-MM-dd HH:mm:ss"'},
            {"name": "n", "type": "Long"}, {"name": "ok", "type": "Boolean"}, {"name": "d", "type": "Double"}]
    for c in cols:
        c["nullable"] = True
    rows = "1;Ada;12.50;-12345678901234567890.1234;2026-12-04;2026-12-04 21:15:30;9000000000;true;1.5\n2;Grace;;;;;;;"
    fixed = {"NB_ROWS": "1", "USE_SINGLEMODE": "false", "USE_INLINECONTENT": "true", "INLINECONTENT": rows, "FIELDSEPARATOR": '";"', "ROWSEPARATOR": '"\\n"'}
    out = os.path.join(d, "sales.parquet")

    def write(tag):
        j = s.job(pid, f"parquet_write_{tag}_{n}", [
            s.comp("tFixedFlowInput_1", "tFixedFlowInput", ff, fixed, {"FLOW": cols}),
            s.comp("tFileOutputParquet_1", "tFileOutputParquet", vo, {"configuration.file": json.dumps(out)}, {"FLOW": cols}),
            s.comp("tJava_1", "tJava", tj, {"CODE": 'System.out.println("FILE=" + globalMap.get("tFileOutputParquet_1_FILE_NAME"));'})],
            [s.flow("row1", "tFixedFlowInput_1", "tFileOutputParquet_1"), s.trigger("OnSubjobOk1", "SUBJOB_OK", "tFixedFlowInput_1", "tJava_1")])
        return s.run(j["id"])

    status, lines, _ = write("a")
    s.check(status == "SUCCEEDED" and lines == ["FILE=" + out], f"writes every type: {status} {lines}")
    status, lines, _ = write("b")
    s.check(status == "SUCCEEDED" and lines == ["FILE=" + os.path.join(d, "sales_1.parquet")], f"keeps the file, writes sales_1.parquet: {lines}")

    j = s.job(pid, f"parquet_read_{n}", [
        s.comp("tFileInputParquet_1", "tFileInputParquet", vi, {"configuration.file": json.dumps(out)}, {"FLOW": cols}),
        s.comp("tLogRow_1", "tLogRow", lr, {"BASIC_MODE": "true", "FIELDSEPARATOR": '"|"'}, {"FLOW": cols})],
        [s.flow("row1", "tFileInputParquet_1", "tLogRow_1")])
    status, lines, _ = s.run(j["id"])
    s.check(status == "SUCCEEDED" and lines == ["1|Ada|12.50|-12345678901234567890.1234|2026-12-04|2026-12-04 21:15:30|9000000000|true|1.5",
                                                 "2|Grace|||||||"], f"reads them back exactly: {lines}")

    try:
        import pyarrow.parquet as pq
        t = pq.read_table(out)
        r = t.to_pylist()[0]
        s.check(str(t.schema.field("amount").type) == "decimal128(10, 2)" and str(r["amount"]) == "12.50"
                and str(r["big"]) == "-12345678901234567890.1234" and str(r["day"]) == "2026-12-04",
                f"pyarrow reads the decimals and the date: {r['amount']} {r['big']} {r['day']}")
    except ImportError:
        print("skip  pyarrow is not installed: the file is not read by another tool")

    bad = [{"name": "id", "type": "Integer", "nullable": True}, {"name": "amount", "type": "BigDecimal", "nullable": True, "length": 5, "precision": 2}]
    j = s.job(pid, f"parquet_too_many_digits_{n}", [
        s.comp("tFixedFlowInput_1", "tFixedFlowInput", ff, dict(fixed, INLINECONTENT="1;12.5\n2;1234.567"), {"FLOW": bad}),
        s.comp("tFileOutputParquet_1", "tFileOutputParquet", vo, {"configuration.file": json.dumps(os.path.join(d, "bad.parquet"))}, {"FLOW": bad})],
        [s.flow("row1", "tFixedFlowInput_1", "tFileOutputParquet_1")])
    status, _, log = s.run(j["id"])
    s.check(status == "FAILED" and "row 2, column amount: the value 1234.567 has more digits after the point" in log, "a decimal that does not fit stops the job")

    # a file of another tool: decimals of every storage, nested columns as JSON; Read columns from file
    ext = os.path.join(d, "pyarrow.parquet")
    shutil.copy(os.path.join(HERE, "..", "parquet", "src", "test", "resources", "fixtures", "pyarrow.parquet"), ext)
    j = s.job(pid, f"parquet_columns_{n}", [s.comp("tFileInputParquet_1", "tFileInputParquet", vi, {"configuration.file": "context.dir + \"/pyarrow.parquet\""}, {"FLOW": []})], [],
              {"default": "Default", "names": ["Default"], "variables": [{"name": "dir", "type": "id_String", "values": {"Default": d}}]})
    r = s.call("POST", f"/api/items/{j['id']}/file-columns", {"component": "tFileInputParquet_1", "context": "Default"})
    got = {c["name"]: c for c in r.get("columns", [])}
    s.check(r.get("ok") and got.get("price", {}).get("type") == "BigDecimal" and got["price"].get("length") == 10 and got["price"].get("precision") == 2,
            f"Read columns from file: {r.get('message') or ', '.join(c['name'] + ' ' + c['type'] for c in r['columns'][:5])}")
    ext_cols = [{"name": "id", "type": "Long"}, {"name": "city", "type": "String"}, {"name": "price", "type": "BigDecimal", "length": 10, "precision": 2},
                {"name": "huge", "type": "BigDecimal", "length": 38, "precision": 6}, {"name": "tags", "type": "String"}]
    j = s.job(pid, f"parquet_read_other_{n}", [
        s.comp("tFileInputParquet_1", "tFileInputParquet", vi, {"configuration.file": json.dumps(ext), "configuration.nestedColumns": "JSON"}, {"FLOW": ext_cols}),
        s.comp("tLogRow_1", "tLogRow", lr, {"BASIC_MODE": "true", "FIELDSEPARATOR": '"|"'}, {"FLOW": ext_cols})],
        [s.flow("row1", "tFileInputParquet_1", "tLogRow_1")])
    status, lines, _ = s.run(j["id"])
    s.check(status == "SUCCEEDED" and lines[:2] == ['1|Lyon|10.50|12345678901234567890.123456|["a","b"]', "2||-3.20||[]"],
            f"reads another tool's file: {lines[:2]}")

    folders(pid, n, d, ff, lr, tj, vi, vo)
    for cloud in [c.strip() for c in os.environ.get("PARQUET_CHECK_CLOUDS", "").split(",") if c.strip()]:
        clouds(cloud, pid, n, d, ff, lr, tj, vi, vo)

    print(f"\n{len(s.failed)} failed" if s.failed else "\nall checks passed")
    return 1 if s.failed else 0


SALES = [{"name": "id", "type": "Integer", "nullable": True}, {"name": "country", "type": "String", "nullable": True},
         {"name": "year", "type": "Integer", "nullable": True}]
SALES_ROWS = "1;SE;2025\n2;NO;2025\n3;SE;2026\n4;DK;2026"


def q(v):
    """A Java string expression."""
    return json.dumps(v)


def write_job(pid, name, ff, tj, vo, params):
    """Rows of SALES into a Parquet Output with these settings; prints FILE_NAME and NB_FILE."""
    fixed = {"NB_ROWS": "1", "USE_SINGLEMODE": "false", "USE_INLINECONTENT": "true", "INLINECONTENT": SALES_ROWS, "FIELDSEPARATOR": '";"', "ROWSEPARATOR": '"\\n"'}
    return s.job(pid, name, [
        s.comp("tFixedFlowInput_1", "tFixedFlowInput", ff, fixed, {"FLOW": SALES}),
        s.comp("tFileOutputParquet_1", "tFileOutputParquet", vo, params, {"FLOW": SALES}),
        s.comp("tJava_1", "tJava", tj, {"CODE": 'System.out.println("FILE=" + globalMap.get("tFileOutputParquet_1_FILE_NAME") + " FILES=" + globalMap.get("tFileOutputParquet_1_NB_FILE"));'})],
        [s.flow("row1", "tFixedFlowInput_1", "tFileOutputParquet_1"), s.trigger("OnSubjobOk1", "SUBJOB_OK", "tFixedFlowInput_1", "tJava_1")])


def read_job(pid, name, lr, tj, vi, params):
    """A Parquet Input with these settings into a tLogRow; prints NB_FILE."""
    return s.job(pid, name, [
        s.comp("tFileInputParquet_1", "tFileInputParquet", vi, params, {"FLOW": SALES}),
        s.comp("tLogRow_1", "tLogRow", lr, {"BASIC_MODE": "true", "FIELDSEPARATOR": '"|"'}, {"FLOW": SALES}),
        s.comp("tJava_1", "tJava", tj, {"CODE": 'System.out.println("FILES=" + globalMap.get("tFileInputParquet_1_NB_FILE"));'})],
        [s.flow("row1", "tFileInputParquet_1", "tLogRow_1"), s.trigger("OnSubjobOk1", "SUBJOB_OK", "tFileInputParquet_1", "tJava_1")])


PARTITIONED = {"configuration.write": "PARTITIONED", "configuration.partitionColumns": [{"": q("country")}, {"": q("year")}]}
FOLDER_SE = {"configuration.read": "FOLDER", "configuration.partitionFilter": [{"column": q("country"), "values": q("SE")}]}


def folders(pid, n, d, ff, lr, tj, vi, vo):
    """1.1.0 on the Job Engine's disk: a partitioned write, then the folder read with a partition filter."""
    folder = os.path.join(d, "sales")
    status, lines, _ = s.run(write_job(pid, f"parquet_partitioned_{n}", ff, tj, vo, dict(PARTITIONED, **{"configuration.file": q(folder)}))["id"])
    made = sorted(os.path.relpath(os.path.join(r, f), folder).split("-")[0] for r, _, fs in os.walk(folder) for f in fs)
    s.check(status == "SUCCEEDED" and lines == [f"FILE={folder} FILES=4"]
            and made == ["country=DK/year=2026/part", "country=NO/year=2025/part", "country=SE/year=2025/part", "country=SE/year=2026/part"],
            f"writes partitioned folders: {status} {lines} {made}")
    status, lines, _ = s.run(read_job(pid, f"parquet_folder_{n}", lr, tj, vi, dict(FOLDER_SE, **{"configuration.file": q(folder)}))["id"])
    s.check(status == "SUCCEEDED" and lines == ["1|SE|2025", "3|SE|2026", "FILES=2"], f"reads the folder with a partition filter: {status} {lines}")


class _Tokens(http.server.BaseHTTPRequestHandler):
    """A stand-in OAuth token endpoint, for the service-account key the GCS checks sign in with."""

    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        b = b'{"access_token":"check-token","expires_in":3600,"token_type":"Bearer"}'
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def log_message(self, *args):
        pass


def gcs_key(d):
    """A service-account key file whose token comes from _Tokens."""
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Tokens)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    pem = subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048"], check=True, capture_output=True, text=True).stdout
    key = {"type": "service_account", "project_id": "check", "private_key_id": "k1", "private_key": pem, "client_email": "etl@check.iam.gserviceaccount.com",
           "client_id": "1", "token_uri": f"http://127.0.0.1:{srv.server_address[1]}/token"}
    path = os.path.join(d, "gcs-key.json")
    with open(path, "w") as f:
        json.dump(key, f)
    os.chmod(path, 0o644)
    return path


def storage(cloud, path, d):
    """The Location settings of a cloud's stand-in."""
    st = "configuration.storage."
    if cloud == "s3":
        return {st + "location": "S3", st + "bucket": q("ophiron-test"), st + "region": q("us-east-1"), st + "pathStyle": "true",
                st + "endpoint": q(os.environ.get("PARQUET_CHECK_S3", "http://127.0.0.1:9020")), st + "s3SignIn": "ACCESS_KEY",
                st + "accessKeyId": q("test"), st + "secretAccessKey": q("test"), st + "path": q(path)}
    if cloud == "gcs":
        return {st + "location": "GCS", st + "bucket": q("ophiron-test"), st + "endpoint": q(os.environ.get("PARQUET_CHECK_GCS", "http://127.0.0.1:9023")),
                st + "gcsSignIn": "SERVICE_ACCOUNT_KEY", st + "keyFile": q(gcs_key(d)), st + "path": q(path)}
    if cloud == "adls":
        return {st + "location": "ADLS", st + "account": q("devstoreaccount1"), st + "container": q("ophiron-test"),
                st + "endpoint": q(os.environ.get("PARQUET_CHECK_AZURE", "http://127.0.0.1:10000/devstoreaccount1")), st + "adlsSignIn": "ACCOUNT_KEY",
                st + "accountKey": q("Eby8vdM02xNOcqFlqUwJPLlmEtlCDXJ1OUzFT50uSRZ6IFsuFq2UVErCz4I6tq/K1SZFPTOtr/KBHBeksoGMGw=="), st + "path": q(path)}
    raise SystemExit(f"PARQUET_CHECK_CLOUDS: unknown cloud {cloud} (s3, gcs, adls)")


def clouds(cloud, pid, n, d, ff, lr, tj, vi, vo):
    """1.1.0 on a cloud's stand-in: one file written and read back, then partitioned folders read with a filter."""
    base = f"check-{n}/"
    status, lines, log = s.run(write_job(pid, f"parquet_{cloud}_write_{n}", ff, tj, vo, storage(cloud, base + "sales.parquet", d))["id"])
    s.check(status == "SUCCEEDED" and len(lines) == 1 and lines[0].endswith(base + "sales.parquet FILES=1"), f"{cloud}: writes a file: {status} {lines}"
            + ("" if status == "SUCCEEDED" else "\n" + log[-1500:]))
    status, lines, log = s.run(read_job(pid, f"parquet_{cloud}_read_{n}", lr, tj, vi, storage(cloud, base + "sales.parquet", d))["id"])
    s.check(status == "SUCCEEDED" and lines == ["1|SE|2025", "2|NO|2025", "3|SE|2026", "4|DK|2026", "FILES=1"], f"{cloud}: reads it back: {status} {lines}"
            + ("" if status == "SUCCEEDED" else "\n" + log[-1500:]))
    status, lines, _ = s.run(write_job(pid, f"parquet_{cloud}_partitioned_{n}", ff, tj, vo, dict(PARTITIONED, **storage(cloud, base + "sales", d)))["id"])
    s.check(status == "SUCCEEDED" and len(lines) == 1 and lines[0].endswith(base + "sales/ FILES=4"), f"{cloud}: writes partitioned folders: {status} {lines}")
    status, lines, _ = s.run(read_job(pid, f"parquet_{cloud}_folder_{n}", lr, tj, vi, dict(FOLDER_SE, **storage(cloud, base + "sales", d)))["id"])
    s.check(status == "SUCCEEDED" and lines == ["1|SE|2025", "3|SE|2026", "FILES=2"], f"{cloud}: reads the folder with a partition filter: {status} {lines}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
