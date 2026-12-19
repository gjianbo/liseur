#!/usr/bin/env python3
"""Markdown 备份验收的数据库助手（throwaway，不进构建）

配套 docs/project-analysis/markdown-backup-acceptance/acceptance-v2.md。
这台镜像没有 sqlite3 二进制，验收脚本里的 `run-as … sqlite3` 跑不通，
所以这里改成：`exec-out run-as cat` 拉库 → Python sqlite3 改 → stdin 写回。

从仓库根目录跑，设备默认 emulator-5554：

    python3 hack/reproducer/acceptance-md-backup/db.py pull
    python3 hack/reproducer/acceptance-md-backup/db.py seed-rows
    python3 hack/reproducer/acceptance-md-backup/db.py baseline
    python3 hack/reproducer/acceptance-md-backup/db.py snapshot
"""
import json
import os
import sqlite3
import subprocess
import sys

ADB = os.environ.get("ADB", "/Volumes/mac/android/sdk/platform-tools/adb")
SERIAL = os.environ.get("SERIAL", "emulator-5554")
PKG = "com.hnwd.liseur.dev"
DIR = "tmp/accept-md-backup"
BASE = DIR + "/baseline.json"
T0 = 1_700_000_000_000

QUERIES = {
    "book": ("mdbooks.db", "select book_id,title,author,chapter_count,source_fingerprint from md_book order by book_id"),
    "chapters": ("mdbooks.db", "select chapter_id,order_sort,ident,title from md_chapter order by order_sort"),
    "progress": ("mdbooks.db", "select book_id,chapter_id,anchor,updated_at,selector,quote_before,quote_highlight,quote_after from md_progress order by book_id"),
    "notes": ("mdbooks.db", "select note_id,book_id,chapter_id,anchor,kind,selected_text,chapter,selector,quote_before,quote_after,created_at,updated_at from md_note order by note_id"),
    "bookmarks": ("mdbooks.db", "select book_id,chapter_id,anchor,text,chapter,selector,created_at from md_bookmark order by anchor"),
    "sessions": ("liseur.db", "select book_url,started_at,ended_at,duration_ms,start_progression,end_progression from reading_sessions order by started_at"),
    "shelf": ("liseur.db", "select url,title from books where url like 'md:%' order by url"),
    "epub_books": ("liseur.db", "select url,title from books where url not like 'md:%' order by url"),
}


def adb(*args, check=True):
    p = subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, text=True)
    if check and p.returncode != 0:
        raise SystemExit("adb " + " ".join(args) + ": " + p.stderr.strip())
    return p.stdout


def pull(name):
    os.makedirs(DIR, exist_ok=True)
    for suffix in ("", "-wal", "-shm"):
        f = name + suffix
        raw = subprocess.run([ADB, "-s", SERIAL, "exec-out", "run-as", PKG, "cat", "databases/" + f],
                             capture_output=True).stdout
        with open(os.path.join(DIR, f), "wb") as out:
            out.write(raw)
        if suffix and not raw:
            path = os.path.join(DIR, f)
            if os.path.exists(path):
                os.remove(path)


def pull_all():
    pull("mdbooks.db")
    pull("liseur.db")


def push(name):
    path = os.path.join(DIR, name)
    data = open(path, "rb").read()
    cmd = "run-as %s sh -c 'cat > databases/%s'" % (PKG, name)
    p = subprocess.run([ADB, "-s", SERIAL, "shell", cmd], input=data, capture_output=True)
    if p.returncode != 0:
        raise SystemExit("push failed: " + p.stderr.decode())
    subprocess.run([ADB, "-s", SERIAL, "shell", "run-as", PKG, "rm", "-f",
                    "databases/" + name + "-wal", "databases/" + name + "-shm"], capture_output=True)


def cell(v):
    return "" if v is None else str(v)


def snapshot():
    out = {}
    for key, (db, q) in QUERIES.items():
        c = sqlite3.connect(os.path.join(DIR, db))
        out[key] = [[cell(v) for v in row] for row in c.execute(q).fetchall()]
        c.close()
    return out


def seed_rows():
    """Apply the three md rows + the reading session, as tmp/accept_md_backup.py seed() does."""
    md = sqlite3.connect(os.path.join(DIR, "mdbooks.db"))
    bid = md.execute("select book_id from md_book limit 1").fetchone()[0]
    c1, t1 = md.execute("select chapter_id,title from md_chapter where book_id=? order by order_sort", (bid,)).fetchone()
    md.execute("insert or replace into md_progress"
               "(book_id,chapter_id,anchor,updated_at,selector,quote_before,quote_highlight,quote_after) values"
               "(?,?,'r:5:10',?,'body > p:nth-of-type(1)','这是第1段。','第1段','每一段')",
               (bid, c1, T0))
    md.execute("insert or replace into md_note"
               "(note_id,book_id,chapter_id,anchor,kind,selected_text,chapter,selector,created_at,updated_at) values"
               "('n-accept-1',?,?,'r:5:10','HIGHLIGHT','第1段',?,'body > p:nth-of-type(1)',?,?)",
               (bid, c1, t1, T0, T0))
    md.execute("insert or replace into md_bookmark"
               "(book_id,chapter_id,anchor,created_at,text,chapter,selector) values"
               "(?,?,'r:20:30',?,'第2段',?,'body > p:nth-of-type(2)')",
               (bid, c1, T0, t1))
    md.commit()
    md.execute("pragma wal_checkpoint(TRUNCATE)")
    md.close()

    li = sqlite3.connect(os.path.join(DIR, "liseur.db"))
    li.execute("insert into reading_sessions"
               "(book_url,started_at,ended_at,last_checkpoint_at,duration_ms,start_progression,end_progression) values"
               "(?,?,?,?,60000,0.1,0.2)",
               ("md:" + bid, T0, T0 + 60000, T0 + 60000))
    li.commit()
    li.execute("pragma wal_checkpoint(TRUNCATE)")
    li.close()

    push("mdbooks.db")
    push("liseur.db")
    print("rows seeded + pushed")


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "status"
    if cmd == "pull":
        pull_all()
        print(json.dumps(snapshot(), ensure_ascii=False, indent=1))
    elif cmd == "snapshot":
        pull_all()
        print(json.dumps(snapshot(), ensure_ascii=False, indent=1))
    elif cmd == "baseline":
        pull_all()
        snap = snapshot()
        json.dump(snap, open(BASE, "w"), ensure_ascii=False)
        print("baseline ->", BASE)
        print(json.dumps(snap, ensure_ascii=False, indent=1))
    elif cmd == "seed-rows":
        pull_all()
        seed_rows()
        pull_all()
        print(json.dumps(snapshot(), ensure_ascii=False, indent=1))
    else:
        raise SystemExit(__doc__)
