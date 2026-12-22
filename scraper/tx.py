"""Builds tx.json for the Tally app from the Texas Lottery's public scratch-off data.

Sources (all public pages on texaslottery.com):
  - scratchoff.csv: every game's prize levels, prizes printed and prizes claimed
  - all.html: links to each game's details page and start dates
  - details pages: overall odds and approximate tickets printed
Details never change for a game, so they are cached in meta.json between runs.
"""
import csv
import io
import json
import os
import re
import sys
import time
import urllib.request
from datetime import datetime, timezone
from html.parser import HTMLParser

BASE = "https://www.texaslottery.com/export/sites/lottery/Games/Scratch_Offs/"
CSV_URL = BASE + "scratchoff.csv"
ALL_URL = BASE + "all.html"
UA = "Mozilla/5.0 (Linux; Android 14) TallyScratchData/1.0"


def get(url, tries=3):
    last = None
    for i in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "*/*"})
            with urllib.request.urlopen(req, timeout=40) as r:
                return r.read().decode("utf-8", "replace")
        except Exception as e:  # noqa: BLE001
            last = e
            time.sleep(3 * (i + 1))
    raise RuntimeError(f"could not load {url}: {last}")


def money_value(level):
    """'1000000' -> 1000000.0, '$1,000' -> 1000.0, anything else -> None."""
    s = level.strip().replace("$", "").replace(",", "")
    try:
        return float(s)
    except ValueError:
        return None


def to_int(s):
    s = (s or "").strip().replace(",", "")
    if not s or s.startswith("-"):
        return 0
    try:
        return int(float(s))
    except ValueError:
        return 0


def parse_csv(text):
    lines = text.splitlines()
    as_of = ""
    m = re.search(r"as of\s+([0-9/]+)", lines[0] if lines else "", re.I)
    if m:
        as_of = m.group(1)
    # find header row
    start = 0
    for i, line in enumerate(lines[:10]):
        if "Game Number" in line:
            start = i
            break
    reader = csv.DictReader(io.StringIO("\n".join(lines[start:])))
    games = {}
    for row in reader:
        num = to_int(row.get("Game Number"))
        if not num:
            continue
        g = games.setdefault(num, {
            "num": num,
            "name": (row.get("Game Name") or "").strip(),
            "price": money_value(row.get("Ticket Price") or "") or 0,
            "closeDate": (row.get("Game Close Date") or "").strip(),
            "prizes": [],
            "totalPrizes": 0,
            "totalClaimed": 0,
        })
        level = (row.get("Prize Level") or "").strip()
        total = to_int(row.get("Total Prizes in Level"))
        claimed = to_int(row.get("Prizes Claimed"))
        if level.upper() == "TOTAL":
            g["totalPrizes"] = total
            g["totalClaimed"] = claimed
            continue
        g["prizes"].append({"label": level, "value": money_value(level), "total": total, "claimed": claimed})
    for g in games.values():
        g["prizes"].sort(key=lambda p: -(p["value"] or 0))
        if not g["totalPrizes"]:
            g["totalPrizes"] = sum(p["total"] for p in g["prizes"])
            g["totalClaimed"] = sum(p["claimed"] for p in g["prizes"])
    return as_of, games


class TableParser(HTMLParser):
    """Collects table rows as lists of (text, [hrefs])."""

    def __init__(self):
        super().__init__()
        self.rows, self.row, self.cell, self.in_cell = [], None, None, False

    def handle_starttag(self, tag, attrs):
        if tag == "tr":
            self.row = []
        elif tag in ("td", "th") and self.row is not None:
            self.cell = {"text": "", "hrefs": []}
            self.in_cell = True
        elif tag == "a" and self.in_cell:
            href = dict(attrs).get("href")
            if href:
                self.cell["hrefs"].append(href)

    def handle_endtag(self, tag):
        if tag in ("td", "th") and self.in_cell and self.row is not None:
            self.cell["text"] = " ".join(self.cell["text"].split())
            self.row.append(self.cell)
            self.in_cell = False
        elif tag == "tr" and self.row is not None:
            if self.row:
                self.rows.append(self.row)
            self.row = None

    def handle_data(self, data):
        if self.in_cell:
            self.cell["text"] += data


def parse_all(html):
    """game number -> {"details": url, "start": "MM/DD/YY"}"""
    p = TableParser()
    p.feed(html)
    out = {}
    for row in p.rows:
        if len(row) < 2:
            continue
        num = to_int(row[0]["text"]) if re.fullmatch(r"\d{3,5}", row[0]["text"]) else 0
        if not num:
            continue
        info = out.setdefault(num, {})
        for c in row:
            for h in c["hrefs"]:
                if "details.html" in h:
                    info["details"] = urllib.request.urljoin(ALL_URL, h)
        if re.fullmatch(r"\d{2}/\d{2}/\d{2,4}", row[1]["text"]):
            info["start"] = row[1]["text"]
    # fallback: any details link whose anchor text is the game number
    for m in re.finditer(r'href="([^"]*details\.html_\d+\.html)"[^>]*>\s*(\d{3,5})\s*<', html):
        out.setdefault(int(m.group(2)), {}).setdefault("details", urllib.request.urljoin(ALL_URL, m.group(1)))
    return out


def parse_details(html):
    d = {}
    html = re.sub(r"<[^>]+>", " ", html)
    html = re.sub(r"&nbsp;|&#160;", " ", html)
    m = re.search(r"odds of winning any prize.{0,200}?are\s+1\s+in\s+([0-9.,]+)", html, re.I | re.S)
    if m:
        d["odds"] = float(m.group(1).replace(",", ""))
    m = re.search(r"approximately\s+([0-9,]+)\s*\*?\s*tickets", html, re.I)
    if m:
        d["tickets"] = int(m.group(1).replace(",", ""))
    return d


def main(out_dir):
    os.makedirs(out_dir, exist_ok=True)
    meta_path = os.path.join(out_dir, "meta.json")
    meta = {}
    if os.path.exists(meta_path):
        with open(meta_path) as f:
            meta = {int(k): v for k, v in json.load(f).items()}

    as_of, games = parse_csv(get(CSV_URL))
    if len(games) < 10:
        sys.exit(f"only {len(games)} games parsed, not publishing")

    try:
        listing = parse_all(get(ALL_URL))
    except Exception as e:  # noqa: BLE001
        print("all.html failed:", e)
        listing = {}

    fetched = 0
    for num in games:
        m = meta.setdefault(num, {})
        info = listing.get(num, {})
        if info.get("start"):
            m["start"] = info["start"]
        if info.get("details"):
            m["details"] = info["details"]
        if ("odds" not in m or "tickets" not in m) and m.get("details") and fetched < 150:
            try:
                m.update(parse_details(get(m["details"])))
                fetched += 1
                time.sleep(0.4)
            except Exception as e:  # noqa: BLE001
                print("details failed", num, e)

    for num, g in games.items():
        m = meta.get(num, {})
        for k in ("odds", "tickets", "start", "details"):
            if k in m:
                g[k] = m[k]
        g["image"] = f"https://www.texaslottery.com/export/sites/lottery/Images/scratchoffs/{num}_img1.gif"

    data = {
        "state": "TX",
        "source": "Texas Lottery Commission public scratch-off data",
        "asOf": as_of,
        "built": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "games": sorted(games.values(), key=lambda g: (-g["price"], g["num"])),
    }
    with open(os.path.join(out_dir, "tx.json"), "w") as f:
        json.dump(data, f, separators=(",", ":"))
    keep = {str(k): v for k, v in meta.items() if k in games}
    with open(meta_path, "w") as f:
        json.dump(keep, f, indent=0, sort_keys=True)
    with_odds = sum(1 for g in games.values() if "odds" in g)
    print(f"as of {as_of}: {len(games)} games, {with_odds} with odds, {fetched} details fetched")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "out")
