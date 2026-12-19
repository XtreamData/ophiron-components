#!/usr/bin/env python3
"""End-to-end checks of the tJSONDoc components against a running Ophiron Web Studio: the package is installed, then
jobs open, read, build, save, compare and merge JSON documents. See studio.py for the settings; besides:

    OPHIRON_FILES   a folder the Job Engine writes in and this machine reads (default /tmp/tlx)

    python3 checks/jsondoc.py <ophiron-jsondoc-x.y.z.tcp>
"""
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import studio as s  # noqa: E402

FILES = os.environ.get("OPHIRON_FILES") or os.environ.get("TALAXIA_FILES", "/tmp/tlx")
q = json.dumps


def errors(log):
    return "\n" + "\n".join([l for l in log.splitlines() if "ERROR" in l or "Exception" in l or "error:" in l][:12])[:3000]


def main(tcp):
    s.sign_in()
    p = s.install(tcp)
    s.check(len(p["components"]) == 9, f"installed {p['id']} {p['version']}: {', '.join(p['components'])}")
    cat = s.catalog()
    v = lambda t: cat[t]["version"]  # noqa: E731
    pid = s.project()
    n = str(int(time.time()))
    d = os.path.join(FILES, "jsondoc-check-" + n)
    os.makedirs(d, exist_ok=True)
    os.chmod(d, 0o777)
    log_row = lambda id_, cols: s.comp(id_, "tLogRow", v("tLogRow"), {"BASIC_MODE": "true", "FIELDSEPARATOR": '"|"'}, {"FLOW": cols})  # noqa: E731
    orders = {"orders": [{"id": 1, "customer": "Ada", "amount": 12.5}, {"id": 2, "customer": "Grace", "amount": 7.25}]}

    # 1. open a document from text, read its orders as rows
    cols = [{"name": "id", "type": "Integer", "nullable": True}, {"name": "customer", "type": "String", "nullable": True},
            {"name": "amount", "type": "BigDecimal", "nullable": True}]
    j = s.job(pid, f"jsondoc_read_{n}", [
        s.comp("tJSONDocOpen_1", "tJSONDocOpen", v("tJSONDocOpen"), {"SETUP": "READ_FROM_INPUT", "JSON_CONTENT": q(json.dumps(orders))}),
        s.comp("tJSONDocInput_1", "tJSONDocInput", v("tJSONDocInput"), {
            "JSON_DOCUMENT": "tJSONDocOpen_1", "PARENT_JSON_PATH": q("$.orders"), "INPUT_STRUCTURE": "ARRAY_OF_OBJECTS",
            "COLUMN_CONFIG": [{"SCHEMA_COLUMN": c["name"], "ATTRIBUTE_ALIAS": '""', "USE": "true", "MISSING_ATTRIBUTE_ALLOWED": "false"} for c in cols]},
            {"FLOW": cols}),
        log_row("tLogRow_1", cols)],
        [s.trigger("OnSubjobOk1", "SUBJOB_OK", "tJSONDocOpen_1", "tJSONDocInput_1"), s.flow("row1", "tJSONDocInput_1", "tLogRow_1")])
    status, lines, log = s.run(j["id"])
    s.check(status == "SUCCEEDED" and lines == ["1|Ada|12.5", "2|Grace|7.25"], f"open and read: {status} {lines}" + ("" if status == "SUCCEEDED" else errors(log)))

    # 2. build a document from rows and save it to a file
    rows = "1;Ada;12.5\n2;Grace;7.25"
    fixed = {"NB_ROWS": "1", "USE_SINGLEMODE": "false", "USE_INLINECONTENT": "true", "INLINECONTENT": rows, "FIELDSEPARATOR": '";"', "ROWSEPARATOR": '"\\n"'}
    out = os.path.join(d, "orders.json")
    j = s.job(pid, f"jsondoc_build_save_{n}", [
        s.comp("tJSONDocOpen_1", "tJSONDocOpen", v("tJSONDocOpen"), {"SETUP": "EMPTY_OBJECT"}),
        s.comp("tFixedFlowInput_1", "tFixedFlowInput", v("tFixedFlowInput"), fixed, {"FLOW": cols}),
        s.comp("tJSONDocOutput_1", "tJSONDocOutput", v("tJSONDocOutput"), {
            "JSON_DOCUMENT": "tJSONDocOpen_1", "PARENT_JSON_PATH": q("$.orders"), "OUTPUT_STRUCTURE": "ARRAY_OF_OBJECTS",
            "COLUMN_CONFIG": [{"SCHEMA_COLUMN": c["name"], "ATTRIBUTE_ALIAS": '""', "USE": "true", "IS_DOC": "false", "OMIT_ATTRIBUTE_IF_NULL": "false"} for c in cols]},
            {"FLOW": cols}),
        s.comp("tJSONDocSave_1", "tJSONDocSave", v("tJSONDocSave"), {"JSON_DOCUMENT": "tJSONDocOpen_1", "OUTPUT_AS_FILE": "true", "OUTPUT_FILE_PATH": q(out), "PRETTY_PRINT": "true"})],
        [s.trigger("OnSubjobOk1", "SUBJOB_OK", "tJSONDocOpen_1", "tFixedFlowInput_1"), s.flow("row1", "tFixedFlowInput_1", "tJSONDocOutput_1"),
         s.trigger("OnSubjobOk2", "SUBJOB_OK", "tFixedFlowInput_1", "tJSONDocSave_1")])
    status, lines, log = s.run(j["id"])
    got = None
    try:
        got = json.load(open(out))
    except (OSError, ValueError):
        pass
    s.check(status == "SUCCEEDED" and got == orders, f"build from rows and save: {status} {got}" + ("" if status == "SUCCEEDED" else errors(log)))

    # 3. compare two documents: one difference
    other = json.loads(json.dumps(orders))
    other["orders"][1]["amount"] = 8.0
    diff_cols = [{"name": c, "type": t, "nullable": True} for c, t in (("JSON_PATH", "String"), ("REF_VALUE_STRING", "String"), ("REF_VALUE_NODE", "Object"),
                                                                      ("TEST_VALUE_STRING", "String"), ("TEST_VALUE_NODE", "Object"), ("TYPE_MISMATCH", "Boolean"))]
    j = s.job(pid, f"jsondoc_diff_{n}", [
        s.comp("tJSONDocOpen_1", "tJSONDocOpen", v("tJSONDocOpen"), {"SETUP": "READ_FROM_INPUT", "JSON_CONTENT": q(json.dumps(orders))}),
        s.comp("tJSONDocOpen_2", "tJSONDocOpen", v("tJSONDocOpen"), {"SETUP": "READ_FROM_INPUT", "JSON_CONTENT": q(json.dumps(other))}),
        s.comp("tJSONDocDiff_1", "tJSONDocDiff", v("tJSONDocDiff"), {
            "REF_SETUP": "READ_FROM_COMPONENTS", "REF_JSON_COMPONENT": "tJSONDocOpen_1", "REF_JSON_PATH": q("$"),
            "TEST_SETUP": "READ_FROM_COMPONENTS", "TEST_JSON_COMPONENT": "tJSONDocOpen_2", "TEST_JSON_PATH": q("$")}, {"FLOW": diff_cols}),
        log_row("tLogRow_1", diff_cols)],
        [s.trigger("OnSubjobOk1", "SUBJOB_OK", "tJSONDocOpen_1", "tJSONDocOpen_2"), s.trigger("OnSubjobOk2", "SUBJOB_OK", "tJSONDocOpen_2", "tJSONDocDiff_1"),
         s.flow("row1", "tJSONDocDiff_1", "tLogRow_1")])
    status, lines, log = s.run(j["id"])
    s.check(status == "SUCCEEDED" and len(lines) == 1 and lines[0].startswith("$.orders[1].amount|7.25|") and "|8.0|" in lines[0], f"compare: {status} {lines}" + ("" if status == "SUCCEEDED" else errors(log)))

    print(f"\n{len(s.failed)} failed" if s.failed else "\nall checks passed")
    return 1 if s.failed else 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
