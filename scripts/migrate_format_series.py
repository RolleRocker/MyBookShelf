#!/usr/bin/env python3
"""One-time migration: move 'Ljudbok' / 'Serie: ...' subject tags into the
format / series / seriesNumber fields and seed series info from the markdown
overview table.  Dry run by default; --apply writes.  Idempotent.

Run with:  python -I scripts/migrate_format_series.py --markdown <file> [--apply]
"""
import argparse
import json
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

SERIES_NUM = re.compile(r"^Serie: (.+?)\s*,\s*Book ([\d.]+)")
SERIES_ONLY = re.compile(r"^Serie: (.+)$")
CHECKED_AT = "2026-09-30"


def call(base, method, path, body=None):
    data = None if body is None else json.dumps(body).encode("utf-8")
    req = urllib.request.Request(base + path, data=data, method=method)
    if body is not None:
        req.add_header("Content-Type", "application/json")
    if method != "GET":
        req.add_header("Origin", base)
    try:
        with urllib.request.urlopen(req) as r:
            return r.status, json.loads(r.read() or "null")
    except urllib.error.HTTPError as e:
        return e.code, None


def parse_tag(tag):
    """Return (series, number|None) or None if the tag is not parseable."""
    m = SERIES_NUM.match(tag)
    if m:
        try:
            num = float(m.group(2))
        except ValueError:
            return None
        return m.group(1).strip(), (int(num) if num == int(num) else num)
    m = SERIES_ONLY.match(tag)
    if m and not re.search(r",\s*Book\b", tag):
        return m.group(1).strip(), None
    return None


def plan_book(book, unparsed):
    subjects = book.get("subjects") or []
    new_subjects, fmt, series, number, has_series = [], None, None, None, False
    for s in subjects:
        if s == "Ljudbok":
            fmt = "AUDIOBOOK"
        elif s.startswith("Serie:"):
            p = parse_tag(s)
            if p is None:
                unparsed.append((book.get("id"), s))
                new_subjects.append(s)  # keep what we cannot parse
            elif not has_series:  # first series tag wins
                series, number = p
                has_series = True
        else:
            new_subjects.append(s)
    changes = {}
    if fmt and book.get("format") != fmt:
        changes["format"] = fmt
    if has_series and (book.get("series") != series or book.get("seriesNumber") != number):
        changes["series"] = series
        changes["seriesNumber"] = number
    if new_subjects != subjects:
        changes["subjects"] = new_subjects or None
    return changes, (series if has_series else book.get("series"))


def parse_markdown(path):
    rows, in_table = [], False
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("## Serieöversikt"):
                in_table = True
                continue
            if in_table and line.startswith("## "):
                break
            if not in_table or not line.startswith("|"):
                continue
            cells = [c.strip() for c in line.strip().strip("|").split("|")]
            if len(cells) < 4 or cells[0] in ("Serie",) or set(cells[0]) <= set("-: "):
                continue

            def clean(v):
                v = v.replace("✔ ", "").replace("✔", "").replace("**", "").strip()
                return None if v in ("?", "—", "-", "") else v

            rows.append((cells[0].replace("🆕", "").strip(), clean(cells[2]), clean(cells[3])))
    return rows


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("--markdown", required=True)
    ap.add_argument("--apply", action="store_true")
    ap.add_argument("--base", default="http://localhost:8080")
    a = ap.parse_args()

    status, books = call(a.base, "GET", "/books")
    if status != 200 or not isinstance(books, list):
        sys.exit("GET /books failed: %s" % status)
    print("mode: %s, books: %d" % ("APPLY" if a.apply else "dry run", len(books)))

    unparsed, planned, known = [], [], set()
    counts = {"format": 0, "series": 0, "number": 0, "subjects": 0}
    for b in books:
        ch, final_series = plan_book(b, unparsed)
        if final_series:
            known.add(final_series.strip().lower())
        if ch:
            planned.append((b, ch))
            counts["format"] += "format" in ch
            counts["series"] += "series" in ch
            counts["number"] += ch.get("seriesNumber") is not None
            counts["subjects"] += "subjects" in ch

    print("books to update: %d (format %d, series %d, with number %d, subjects rewritten %d)"
          % (len(planned), counts["format"], counts["series"], counts["number"], counts["subjects"]))
    print("unparsed Serie: tags: %d" % len(unparsed))
    for bid, t in unparsed:
        print("  book %s: %r" % (bid, t))
    if not a.apply:
        print("sample planned changes:")
        for b, ch in planned[:3] + planned[len(planned) // 2:len(planned) // 2 + 2]:
            print("  %s %r -> %s" % (b["id"], b.get("title"), json.dumps(ch, ensure_ascii=False)))

    failed = 0
    if a.apply:
        for b, ch in planned:
            s, _ = call(a.base, "PUT", "/books/%s" % b["id"], ch)
            if s != 200:
                failed += 1
                print("  PUT book %s failed: %s" % (b["id"], s))
        print("books updated: %d, failed: %d" % (len(planned) - failed, failed))

    rows = parse_markdown(a.markdown)
    seeded, unmatched, series_errors = 0, [], 0
    for name, latest, upcoming in rows:
        if a.apply:
            s, _ = call(a.base, "GET", "/series?name=" + urllib.parse.quote(name, safe=""))
            if s not in (200, 404):
                series_errors += 1
                print("  GET series %r failed: %s" % (name, s))
                continue
            found = s == 200
        else:
            found = name.strip().lower() in known
        if not found:
            unmatched.append(name)
            continue
        body = {"checkedAt": CHECKED_AT}
        if latest:
            body["latestReleased"] = latest
        if upcoming and upcoming.lower() == "avslutad":
            # finished series: a non-blank upcoming would count as active
            body["notes"] = "Series finished"
        elif upcoming:
            body["upcoming"] = upcoming
        print("  series %r -> %s" % (name, json.dumps(body, ensure_ascii=False)))
        if a.apply:
            s, _ = call(a.base, "PUT", "/series?name=" + urllib.parse.quote(name, safe=""), body)
            if s != 200:
                series_errors += 1
                print("  PUT series %r failed: %s" % (name, s))
                continue
        seeded += 1
    print("markdown series rows: %d, %s: %d, unmatched: %d, errors: %d"
          % (len(rows), "seeded" if a.apply else "predicted matched", seeded, len(unmatched), series_errors))
    for n in unmatched:
        print("  unmatched: %s" % n)
    if failed or series_errors:
        sys.exit(1)


if __name__ == "__main__":
    main()
