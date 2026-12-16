#!/usr/bin/env python3
"""Sync MyBookShelf with an Audible library export and purchase history.

Dry run by default (prints what would change); --apply writes through the REST API.
Idempotent: running it twice changes nothing the second time.

Inputs, produced in a logged-in browser on audible.com (fetch() from the console;
from a script add ?ipRedirectOverride=true or Audible redirects by country):
  --export     library export JSON: {"books": [{asin, title, authors, narrators,
               series ("Name , Book N"), finished, cover}, ...]}. Source: fetch
               /library/titles?pageSize=50&page=N and parse .adbl-library-content-row;
               finished = #time-remaining-finished-<ASIN> not inside .bc-pub-hidden
  --purchases  purchase history: whitespace-separated tokens ASIN+YYMMDD
               (e.g. B0HS2SC194261208), one per order line. Source: fetch
               /account/purchase-history?tf=orders&df=<year>&pn=N for every year;
               the ASIN comes from the row's /pd/ link, rows without a date belong
               to the order above

What it does, per export entry matched to a library audiobook (by title; duplicates
by the "Narrator: ..." tag):
  - purchasedAt = latest purchase date of that ASIN (when it differs)
  - "Audible Plus" tag on titles without a purchase; removed once bought
  - finished on Audible but not FINISHED/DNF here -> FINISHED
Export entries with no library book are created (AUDIOBOOK, series, narrator tag,
cover URL, purchase date). Library audiobooks missing from the export are only reported.

Series shelves: a shelf whose name equals a series name (case and surrounding spaces
ignored) gets every library book of that series that is not on it yet, and is then put
back in series order (books that are not in the series keep their place at the end).
Books are never removed from a shelf, and a shelf nothing was added to is not reordered.

Run with:  python -I scripts/audible_sync.py --export <json> --purchases <txt> [--apply]
"""
import argparse
import json
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

PLUS_TAG = "Audible Plus"
NARRATOR = "Narrator: "
SERIES = re.compile(r"^(.+?)\s*,\s*Book\s+([\d.]+)")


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
        return e.code, e.read().decode("utf-8", "replace")[:300]


def load_purchases(path):
    dates = {}
    for tok in open(path, encoding="utf-8").read().split():
        asin, d = tok[:10], tok[10:]
        if len(d) != 6 or not d.isdigit():
            sys.exit(f"bad purchase token: {tok!r}")
        date = f"20{d[:2]}-{d[2:4]}-{d[4:6]}"
        dates[asin] = max(dates.get(asin, date), date)
    return dates


def narrator_tag(entry):
    names = entry.get("narrators") or []
    if isinstance(names, str):
        names = [names]
    return NARRATOR + ", ".join(names) if names else None


def norm(title):
    return (title or "").strip().lower()


def series_key(name):
    return (name or "").strip().lower()


def series_order(b):
    n = b.get("seriesNumber")
    return (n is None, n or 0, norm(b.get("title")))


def sync_series_shelves(base, apply, pending=()):
    """Adds missing series books to series shelves; returns how many were (or would be) added.

    pending: series names of books that a dry run would create, reported but not added.
    """
    status, shelves = call(base, "GET", "/shelves")
    if status != 200:
        print("  GET /shelves failed:", status, shelves)
        return 0
    status, books = call(base, "GET", "/books")
    if status != 200:
        print("  GET /books failed:", status, books)
        return 0
    by_series = {}
    for b in books:
        if b.get("series"):
            by_series.setdefault(series_key(b["series"]), []).append(b)
    added_total = 0
    for summary in shelves:
        key = series_key(summary["name"])
        series_books = by_series.get(key)
        if not series_books:
            continue
        status, shelf = call(base, "GET", "/shelves/" + summary["id"])
        if status != 200:
            print("  GET shelf failed:", summary["name"], status, shelf)
            continue
        on_shelf = [b["id"] for b in shelf.get("books") or []]
        missing = [b for b in sorted(series_books, key=series_order) if b["id"] not in on_shelf]
        coming = sum(1 for p in pending if series_key(p) == key)
        if not missing and not coming:
            continue
        print(f"  shelf {summary['name']}: +{len(missing)} existing"
              + (f", +{coming} new after --apply" if coming else ""),
              [b["title"][:40] for b in missing][:5])
        added_total += len(missing) + coming
        if not apply or not missing:
            continue
        for b in missing:
            s, r = call(base, "POST", f"/shelves/{summary['id']}/books", {"bookId": b["id"]})
            if s not in (200, 201):
                print("    add failed", b["title"][:40], s, r)
        status, shelf = call(base, "GET", "/shelves/" + summary["id"])
        series_ids = {b["id"] for b in series_books}
        current = shelf.get("books") or []
        order = [b["id"] for b in sorted((b for b in current if b["id"] in series_ids), key=series_order)]
        order += [b["id"] for b in current if b["id"] not in series_ids]
        s, r = call(base, "PUT", f"/shelves/{summary['id']}/books/reorder", {"order": order})
        if s != 200:
            print("    reorder failed", s, r)
    return added_total


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--export", required=True)
    ap.add_argument("--purchases", required=True)
    ap.add_argument("--base", default="http://127.0.0.1:8080")
    ap.add_argument("--apply", action="store_true", help="write changes (default: dry run)")
    args = ap.parse_args()

    export = json.load(open(args.export, encoding="utf-8"))["books"]
    bought = load_purchases(args.purchases)
    status, books = call(args.base, "GET", "/books")
    if status != 200:
        sys.exit(f"GET /books failed: {status} {books}")

    by_title = {}
    for b in books:
        if b.get("format") == "AUDIOBOOK":
            by_title.setdefault(norm(b.get("title")), []).append(b)

    updates, creates, ambiguous, used = [], [], [], set()
    seen_asins = set()
    for e in export:
        if e["asin"] in seen_asins:
            continue
        seen_asins.add(e["asin"])
        cands = [b for b in by_title.get(norm(e["title"]), []) if b["id"] not in used]
        tag = narrator_tag(e)
        if len(cands) > 1 and tag:
            cands = [b for b in cands if tag in (b.get("subjects") or [])] or cands
        if len(cands) > 1:
            ambiguous.append(e["title"])
            continue
        purchased = bought.get(e["asin"])
        if not cands:
            creates.append((e, purchased, tag))
            continue
        b = cands[0]
        used.add(b["id"])
        change = {}
        if purchased and b.get("purchasedAt") != purchased:
            change["purchasedAt"] = purchased
        subjects = list(b.get("subjects") or [])
        new_subjects = [s for s in subjects if s != PLUS_TAG] + ([] if purchased else [PLUS_TAG])
        if new_subjects != subjects:
            change["subjects"] = new_subjects
        if e.get("finished") and b.get("readStatus") not in ("FINISHED", "DNF"):
            change["readStatus"] = "FINISHED"
        if change:
            updates.append((b, change))

    in_export = {norm(e["title"]) for e in export}
    missing = [b["title"] for b in books
               if b.get("format") == "AUDIOBOOK" and norm(b.get("title")) not in in_export]

    print(f"export {len(seen_asins)} titles, {len(bought)} purchased ASINs, library {len(books)} books")
    print(f"updates: {len(updates)}   new books: {len(creates)}   ambiguous: {len(ambiguous)}   "
          f"library audiobooks not in export: {len(missing)}")
    for b, ch in updates[:15]:
        print("  update", b["title"][:50], "->", ch)
    for e, p, _ in creates[:15]:
        print("  create", e["title"][:50], "| bought", p or "no (Plus)")
    for t in ambiguous:
        print("  ambiguous (skipped):", t[:60])
    for t in missing[:15]:
        print("  not in export (returned? added by hand?):", (t or "")[:60])

    if not args.apply:
        pending = [SERIES.match(e.get("series") or "") for e, _, _ in creates]
        n = sync_series_shelves(args.base, False, [m.group(1) for m in pending if m])
        print(f"series shelves: {n} books to add")
        print("\nDry run: nothing written. Re-run with --apply.")
        return

    failed = 0
    for b, ch in updates:
        s, r = call(args.base, "PUT", "/books/" + b["id"], ch)
        if s != 200:
            failed += 1
            print("  PUT failed", b["title"][:40], s, r)
    for e, purchased, tag in creates:
        body = {
            "title": e["title"],
            "author": ", ".join(e.get("authors") or []) or None,
            "format": "AUDIOBOOK",
            "readStatus": "FINISHED" if e.get("finished") else "WANT_TO_READ",
            "coverUrl": e.get("cover"),
            "subjects": [t for t in (tag, None if purchased else PLUS_TAG) if t],
        }
        if purchased:
            body["purchasedAt"] = purchased
        m = SERIES.match(e.get("series") or "")
        if m:
            body["series"], body["seriesNumber"] = m.group(1), float(m.group(2))
        s, r = call(args.base, "POST", "/books", body)
        if s != 201:
            failed += 1
            print("  POST failed", e["title"][:40], s, r)
    print(f"applied: {len(updates)} updates, {len(creates)} new books, {failed} failed")
    print(f"series shelves: {sync_series_shelves(args.base, True)} books added")


if __name__ == "__main__":
    main()
