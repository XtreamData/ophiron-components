#!/usr/bin/env python3
"""End-to-end checks of tPostgresqlCDCInput (ophiron-postgresql-cdc), through a running studio, its build service and a
Job Engine, against real PostgreSQL servers: one of 15 or later and one of 10 to 14.

    CDC_SERVERS="127.0.0.1:5516,127.0.0.1:5514" OPHIRON_PASSWORD=... python3 checks/postgresql_cdc.py [dist/ophiron-postgresql-cdc-<v>.tcp]

CDC_SERVERS: host:port of each server, as the Job Engine and the build service reach them (psql on this machine too).
Each has a database shop owned by the user cdc (password cdcpass, REPLICATION) and wal_level = logical:

    CREATE ROLE cdc LOGIN REPLICATION PASSWORD 'cdcpass'; CREATE DATABASE shop OWNER cdc;

Optional: CDC_NO_LOGICAL, host:port of a server with wal_level = replica and the same database and user (Check CDC
setup must say so). See studio.py for the studio's settings. What is checked, on each server:

- every start option, with and without a filter: replaying the rows the runs gave yields exactly a direct query of the
  source (the rows that match the filter);
- rows updated into and out of the filter arrive as INSERT and DELETE, on both versions (on 10-14 the job filters);
- a run that fails half-way moves nothing: the next run gives the same changes again, and nothing is lost;
- the stop after N quiet seconds, the change limit (a transaction never split), the time limit;
- 10 tables in one component, in commit order across tables;
- the version check (15 and later on a 14 server stops before anything), and Check CDC setup on each problem.
"""
import json
import os
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import studio as s  # noqa: E402

SERVERS = [x.strip() for x in os.environ.get("CDC_SERVERS", "127.0.0.1:5516,127.0.0.1:5514").split(",") if x.strip()]
CDC = ["cdc_operation:String", "cdc_commit_time:Date", "cdc_transaction:Long", "cdc_position:String", "cdc_table:String"]


def psql(server, sql):
    host, port = server.split(":")
    r = subprocess.run(["psql", "-h", host, "-p", port, "-U", "cdc", "-d", "shop", "-v", "ON_ERROR_STOP=1", "-At", "-F", "|", "-c", sql],
                       env=dict(os.environ, PGPASSWORD="cdcpass"), capture_output=True, text=True)
    if r.returncode:
        raise RuntimeError(r.stderr)
    return [line for line in r.stdout.splitlines() if line]


def version(server):
    return int(psql(server, "SHOW server_version_num")[0])


def cols(spec):
    out = []
    for c in spec:
        n, t = c.split(":")
        col = {"name": n, "type": t, "nullable": True}
        if t == "Date":
            col["pattern"] = '"yyyy-MM-dd HH:mm:ss"'
        out.append(col)
    return out


ORDERS = ["id:Integer", "region:String", "posting_date:String", "amount:BigDecimal"]
LINES = ["order_id:Integer", "line:Integer", "qty:Integer"]


def reset(server, slot, extra_tables=0):
    psql(server, f"SELECT pg_drop_replication_slot(slot_name) FROM pg_replication_slots WHERE slot_name = '{slot}'")
    psql(server, f"DROP PUBLICATION IF EXISTS {slot}")
    psql(server, "DROP TABLE IF EXISTS orders, order_lines" + "".join(f", t{i}" for i in range(1, 11)))
    psql(server, "CREATE TABLE orders (id int PRIMARY KEY, region text, posting_date date, amount numeric(10,2))")
    psql(server, "ALTER TABLE orders REPLICA IDENTITY FULL")
    psql(server, "CREATE TABLE order_lines (order_id int, line int, qty int, PRIMARY KEY (order_id, line))")
    psql(server, "INSERT INTO orders SELECT i, (ARRAY['SE','NO','DK'])[1 + i % 3], date '2021-12-01' + i * 10, i * 1.5 FROM generate_series(1, 30) i")
    psql(server, "INSERT INTO order_lines SELECT i, 1, i % 4 + 1 FROM generate_series(1, 30) i")
    for i in range(1, extra_tables + 1):
        psql(server, f"CREATE TABLE t{i} (id int PRIMARY KEY, v int)")


def job(pid, name, server, tables, start="COPY_THEN_CHANGES", ver="V15", idle="5", fail_after=None, **more):
    """tPostgresqlCDCInput on the tables [(table, filter, columns)], each link to a tLogRow (basic: values with |)."""
    host, port = server.split(":")
    rows = [{"SCHEMA": '"public"', "TABLE": f'"{t}"', "FILTER": json.dumps(f) if f else '""', "LINK": t} for t, f, _ in tables]
    params = {"USE_EXISTING_CONNECTION": "false", "HOST": json.dumps(host), "PORT": json.dumps(port), "DBNAME": '"shop"', "USER": '"cdc"',
              "PASS": {"secret": None, "value": "cdcpass"}, "PROPERTIES": '""', "PG_VERSION": ver, "TABLES": rows, "START_WITH": start,
              "IDLE_SECONDS": idle, "MAX_MINUTES": more.get("minutes", "15"), "MAX_CHANGES": json.dumps(more.get("changes", "")),
              "SLOT_NAME": json.dumps(name), "FETCH_SIZE": "7", "BEFORE_VALUES": "false", "COPY_GENERATION": '""'}
    comps = [s.comp("tPostgresqlCDCInput_1", "tPostgresqlCDCInput", "1.0", params, {t: cols(CDC + c) for t, _, c in tables})]
    links = []
    for k, (t, _, c) in enumerate(tables, 1):
        schema = cols(CDC + c)
        if fail_after is not None and k == 1:
            # the first table's rows go through a tJavaRow that fails at a row: the run fails half-way
            code = f'if (((Integer) globalMap.getOrDefault("seen", 0)) >= {fail_after}) throw new RuntimeException("failing on purpose");\n'
            code += 'globalMap.put("seen", ((Integer) globalMap.getOrDefault("seen", 0)) + 1);\n'
            code += "".join(f"output_row.{x['name']} = input_row.{x['name']};\n" for x in schema)
            comps.append(s.comp("tJavaRow_1", "tJavaRow", "0.102", {"CODE": code}, {"FLOW": schema}))
            links.append(dict(s.flow(t, "tPostgresqlCDCInput_1", "tJavaRow_1"), schema=t))
            comps.append(s.comp(f"tLogRow_{k}", "tLogRow", "0.102", {"BASIC_MODE": "true", "FIELDSEPARATOR": '"|"'}, {"FLOW": schema}))
            links.append(s.flow(f"after_{t}", "tJavaRow_1", f"tLogRow_{k}"))
        else:
            comps.append(s.comp(f"tLogRow_{k}", "tLogRow", "0.102", {"BASIC_MODE": "true", "FIELDSEPARATOR": '"|"'}, {"FLOW": schema}))
            links.append(dict(s.flow(t, "tPostgresqlCDCInput_1", f"tLogRow_{k}"), schema=t))
    return s.job(pid, name, comps, links)["id"]


def run(job_id):
    status, out, log = s.run(job_id)
    rows = [line.split("|") for line in out if "|" in line and line.split("|")[0] in ("COPY", "INSERT", "UPDATE", "DELETE")]
    report = next((json.loads(line[12:]) for line in out if line.startswith("OPHIRON-CDC ")), None)
    return status, rows, report, log


def replay(state, rows, table, key):
    """Applies a run's rows of one table to the state {key: values}: what a target written on the key would hold."""
    for r in rows:
        if r[4] != "public." + table:
            continue
        vals = r[5:]
        k = tuple(vals[i] for i in key)
        if r[0] == "DELETE":
            state.pop(k, None)
        else:
            state[k] = vals
    return state


def orders_now(server, where="true"):
    return {(x.split("|")[0],): x.split("|") for x in psql(server, f"SELECT id, region, posting_date, amount FROM orders WHERE {where}")}


def changes(server):
    psql(server, "INSERT INTO orders VALUES (101, 'SE', '2023-01-01', 5), (102, 'NO', '2023-01-02', 6)")
    # (ids 1-30: region SE when id % 3 = 0, NO when 1, DK when 2; posting_date 2022 and later from id 4)
    psql(server, "UPDATE orders SET region = 'SE' WHERE id = 7")      # NO -> SE: into the filter
    psql(server, "UPDATE orders SET region = 'NO' WHERE id = 12")     # SE -> NO: out of it
    psql(server, "UPDATE orders SET amount = amount + 1 WHERE id IN (6, 8)")
    psql(server, "DELETE FROM orders WHERE id IN (9, 10)")
    psql(server, "BEGIN; INSERT INTO orders VALUES (103, 'SE', '2023-02-01', 7); INSERT INTO order_lines VALUES (103, 1, 9); COMMIT")


def check_server(pid, server):
    v = version(server)
    ver = "V15" if v >= 150000 else "V10"
    tag = f"PG {v // 10000}"
    filt = "region = 'SE' AND posting_date >= '2022-01-01'"
    print(f"--- {server} ({tag}, setting {ver})")

    # every start option, with and without a filter
    for start in ("COPY_ONLY", "COPY_THEN_CHANGES", "CHANGES_ONLY"):
        for f in (None, filt):
            name = f"cdc_{start.lower()}_{'f' if f else 'n'}_{v // 10000}"
            reset(server, name)
            jid = job(pid, name, server, [("orders", f, ORDERS)], start, ver)
            st, rows, rep, log = run(jid)
            ok = st == "SUCCEEDED"
            state = replay({}, rows, "orders", [0])
            if start != "CHANGES_ONLY":
                expect = orders_now(server, f or "true")
                s.check(ok and state == expect, f"{tag} {start} {'filter' if f else 'all'}: first run copies {len(expect)} rows (got {len(state)})")
            else:
                s.check(ok and not rows, f"{tag} {start}: first run reads nothing that was there before")
            changes(server)
            st, rows2, rep, log = run(jid)
            if start == "COPY_ONLY":
                state = replay({}, rows2, "orders", [0])
                s.check(st == "SUCCEEDED" and state == orders_now(server, f or "true") and all(r[0] == "COPY" for r in rows2),
                        f"{tag} {start}: the next run copies again")
                continue
            state2 = replay(state if start != "CHANGES_ONLY" else {}, rows2, "orders", [0])
            if start == "CHANGES_ONLY":
                ops = sorted((r[0], r[5]) for r in rows2)
                want = [("DELETE", "10"), ("DELETE", "9"), ("INSERT", "101"), ("INSERT", "102"), ("INSERT", "103"), ("UPDATE", "12"), ("UPDATE", "6"),
                        ("UPDATE", "7"), ("UPDATE", "8")]
                if f:
                    # 7 moved in: INSERT; 12 moved out: DELETE; 6 changed inside; 9 deleted inside; 8, 10, 102 outside
                    want = [("DELETE", "12"), ("DELETE", "9"), ("INSERT", "101"), ("INSERT", "103"), ("INSERT", "7"), ("UPDATE", "6")]
                s.check(st == "SUCCEEDED" and ops == sorted(want), f"{tag} {start} {'filter' if f else 'all'}: the changes {ops}")
            else:
                s.check(st == "SUCCEEDED" and state2 == orders_now(server, f or "true"),
                        f"{tag} {start} {'filter' if f else 'all'}: copy + changes = the source now ({len(state2)} rows)")
                if f:
                    moved = {(r[0], r[5]) for r in rows2}
                    s.check(("INSERT", "7") in moved and ("DELETE", "12") in moved, f"{tag} filter: into it INSERT, out of it DELETE")
            st, rows3, _, _ = run(jid)
            s.check(st == "SUCCEEDED" and not rows3, f"{tag} {start}: a third run has nothing to read")

    # a run that fails half-way: nothing lost, the same changes again
    name = f"cdc_fail_{v // 10000}"
    reset(server, name)
    good = job(pid, name, server, [("orders", None, ORDERS), ("order_lines", None, LINES)], "CHANGES_ONLY", ver)
    run(good)
    changes(server)
    bad = job(pid, name + "_x", server, [("orders", None, ORDERS), ("order_lines", None, LINES)], "CHANGES_ONLY", ver, fail_after=3)
    # the failing job uses the same slot as the good one
    doc = s.call("GET", "/api/items/" + bad)
    doc["content"]["components"][0]["params"]["SLOT_NAME"] = json.dumps(name)
    s.call("POST", f"/api/items/{bad}/lock")
    s.call("PUT", f"/api/items/{bad}", {"document": doc, "comment": "same slot"})
    s.call("DELETE", f"/api/items/{bad}/lock")
    st, rows, rep, log = run(bad)
    s.check(st == "FAILED" and rep and rep["stopped"] == "error" and rep["confirmed"] is None, f"{tag}: a run failing at its 4th row fails and confirms nothing")
    st, rows, rep, _ = run(good)
    ops = [(r[0], r[4], r[5]) for r in rows]
    s.check(st == "SUCCEEDED" and len(ops) == 10 and ("INSERT", "public.order_lines", "103") in ops, f"{tag}: the next run reads the same 10 changes ({len(ops)})")
    # commit order across tables: the transaction's order, then its line
    i, j = ops.index(("INSERT", "public.orders", "103")), ops.index(("INSERT", "public.order_lines", "103"))
    s.check(i < j, f"{tag}: rows leave in commit order across tables")

    # the change limit: a transaction of 3 is not split
    name = f"cdc_limit_{v // 10000}"
    reset(server, name)
    jid = job(pid, name, server, [("orders", None, ORDERS)], "CHANGES_ONLY", ver, changes="2")
    run(jid)
    psql(server, "BEGIN; INSERT INTO orders VALUES (201,'SE','2023-01-01',1); INSERT INTO orders VALUES (202,'SE','2023-01-01',1);"
                 " INSERT INTO orders VALUES (203,'SE','2023-01-01',1); COMMIT")
    psql(server, "INSERT INTO orders VALUES (204,'SE','2023-01-01',1)")
    st, rows, rep, _ = run(jid)
    s.check(st == "SUCCEEDED" and len(rows) == 3 and rep["stopped"].startswith("change limit"), f"{tag}: change limit 2 stops after the transaction of 3")
    st, rows, rep, _ = run(jid)
    s.check(st == "SUCCEEDED" and [r[5] for r in rows] == ["204"], f"{tag}: the next run reads the rest")

    # the quiet stop, and the time limit while changes keep coming
    t0 = time.time()
    st, rows, rep, _ = run(jid)
    s.check(st == "SUCCEEDED" and rep["stopped"] == "no changes for 5 seconds", f"{tag}: stops after 5 quiet seconds ({time.time() - t0:.0f} s in all)")
    if os.environ.get("CDC_SLOW"):
        jid = job(pid, name, server, [("orders", None, ORDERS)], "CHANGES_ONLY", ver, minutes="1", idle="30")
        stop = threading.Event()

        def writer():
            n = 1000
            while not stop.is_set():
                psql(server, f"INSERT INTO orders VALUES ({n}, 'SE', '2023-01-01', 1)")
                n += 1
                time.sleep(0.5)
        w = threading.Thread(target=writer)
        w.start()
        st, rows, rep, _ = run(jid)
        stop.set()
        w.join()
        s.check(st == "SUCCEEDED" and rep["stopped"].startswith("time limit"), f"{tag}: the time limit stops a run that never gets quiet ({len(rows)} rows)")

    # 10 tables, one transaction through them all in an order of its own
    name = f"cdc_ten_{v // 10000}"
    reset(server, name, extra_tables=10)
    tables = [(f"t{i}", None, ["id:Integer", "v:Integer"]) for i in range(1, 11)]
    jid = job(pid, name, server, tables, "CHANGES_ONLY", ver)
    run(jid)
    order = [7, 2, 10, 1, 5, 3, 9, 4, 8, 6]
    psql(server, "BEGIN; " + "".join(f"INSERT INTO t{i} VALUES (1, {i}); " for i in order) + "COMMIT")
    st, rows, rep, _ = run(jid)
    s.check(st == "SUCCEEDED" and [r[4] for r in rows] == [f"public.t{i}" for i in order], f"{tag}: 10 tables, rows in commit order")

    # the version check: 15 and later on an older server stops before anything
    if v < 150000:
        name = f"cdc_version_{v // 10000}"
        reset(server, name)
        jid = job(pid, name, server, [("orders", None, ORDERS)], "CHANGES_ONLY", "V15")
        st, rows, rep, log = run(jid)
        slot = psql(server, f"SELECT count(*) FROM pg_replication_slots WHERE slot_name = '{name}'")[0]
        s.check(st == "FAILED" and "is set to 15 and later. Set it to 10 to 14." in log and slot == "0",
                f"{tag}: set to 15 and later, the run stops before it reads or makes anything")


def check_setup(pid, server, no_logical=None):
    """Check CDC setup through the studio, as its dialog asks it."""
    v = version(server)
    tag = f"PG {v // 10000}"
    name = f"cdc_setup_{v // 10000}"
    reset(server, name)
    psql(server, "ALTER TABLE orders REPLICA IDENTITY DEFAULT")

    def lines(srv, tables, ver="V15"):
        jid = job(pid, name, srv, tables, "CHANGES_ONLY", ver)
        doc = s.call("GET", "/api/items/" + jid)
        r = s.call("POST", f"/api/items/{jid}/db-meta", {"action": "cdc-check", "document": doc, "component": "tPostgresqlCDCInput_1", "context": "Default"})
        return {l["check"]: l for l in r.get("lines", [])}, r

    got, r = lines(server, [("orders", "region = 'SE'", ORDERS)])
    if v >= 150000:
        s.check(got.get("Version", {}).get("status") == "ok" and got.get("Replica identity", {}).get("status") == "error"
                and "REPLICA IDENTITY FULL" in got["Replica identity"]["fix"], f"{tag} Check CDC setup: a filter on a column outside the key needs FULL")
    else:
        s.check(got.get("Version", {}).get("status") == "error" and got["Version"].get("set") == "PG_VERSION=V10", f"{tag} Check CDC setup: 15 and later on 14 is an error, with Use 10 to 14")
    got, r = lines(server, [("orders", "region = ", ORDERS)], "V10")
    s.check(got.get("Filters", {}).get("status") == "error", f"{tag} Check CDC setup: a filter that is not valid SQL")
    got, r = lines(server, [("orders", "posting_date >= now()", ORDERS)], "V10")
    s.check(got.get("Filters", {}).get("status") == "error" and "now" in got["Filters"]["message"], f"{tag} Check CDC setup: now() is refused")
    got, r = lines(server, [("nope", None, ORDERS)], "V10")
    s.check(got.get("Tables", {}).get("status") == "error", f"{tag} Check CDC setup: a table that does not exist")
    got, r = lines(server, [("order_lines", None, LINES)], "V10")
    s.check(all(l["status"] in ("ok", "warning", "info") for l in got.values()) and got.get("Slot", {}).get("create") == "true",
            f"{tag} Check CDC setup: all OK, the slot to be made ({', '.join(k + '=' + l['status'] for k, l in got.items())})")
    jid = job(pid, name, server, [("order_lines", None, LINES)], "CHANGES_ONLY", "V10")
    doc = s.call("GET", "/api/items/" + jid)
    r = s.call("POST", f"/api/items/{jid}/db-meta", {"action": "cdc-create", "document": doc, "component": "tPostgresqlCDCInput_1", "context": "Default"})
    made = psql(server, f"SELECT count(*) FROM pg_replication_slots WHERE slot_name = '{name}'")[0]
    s.check(made == "1", f"{tag} Create publication and slot now makes them")
    if no_logical:
        got, r = lines(no_logical, [("orders", None, ORDERS)], "V10")
        s.check(got.get("Logical replication", {}).get("status") == "error" and "wal_level" in got["Logical replication"]["fix"],
                f"Check CDC setup: wal_level replica is an error, with the statement to run")


def main():
    s.sign_in()
    if len(sys.argv) > 1:
        p = s.install(sys.argv[1])
        s.check(p["id"] == "ophiron-postgresql-cdc", f"installed {p['id']} {p['version']}")
    pid = s.project()
    for server in SERVERS:
        check_server(pid, server)
        check_setup(pid, server, os.environ.get("CDC_NO_LOGICAL") if server == SERVERS[0] else None)
    print(f"\n{len(s.failed)} failed" if s.failed else "\nall passed")
    sys.exit(1 if s.failed else 0)


if __name__ == "__main__":
    main()
