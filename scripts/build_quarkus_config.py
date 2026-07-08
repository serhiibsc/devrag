#!/usr/bin/env python3
"""Prepare the Quarkus config-reference corpus data (the config-default gap).

The Quarkus config default-value tables are build-time generated, so AsciiDoc cannot answer queries
like "default quarkus.http.port”. This script
- uses a cached /tmp copy if present; pass --refetch to force a fresh download
- fetches quarkus.io’s all-config page
- groups ~5000 properties into ~130 extension sections
- writes one JSON doc per extension to `data/quarkus-config/config-reference.jsonl`

Each doc has a `properties` array with one entry per property (`anchor` + `text`), 
enabling `QuarkusConfigDocsSource` to emit one `DocSection` the `Chunker` 
to create one high-signal chunk per property (e.g., “quarkus.http.port = 8080”),
so exact queries rank correctly; `source` is the base URL and the Chunker appends `#<anchor>`.

Quarkus docs are Apache-2.0; the emitted `source` URLs attribute quarkus.io.
"""
import json
import re
import sys
import urllib.request
from pathlib import Path

URL = "https://quarkus.io/guides/all-config"
CACHE = Path("/tmp/qk-all-config.html")
OUT = Path(__file__).resolve().parent.parent / "data" / "quarkus-config" / "config-reference.jsonl"

try:
    from bs4 import BeautifulSoup
except ImportError:
    sys.exit("pip install beautifulsoup4")


def load_html() -> str:
    if CACHE.exists() and "--refetch" not in sys.argv:
        return CACHE.read_text(encoding="utf-8", errors="replace")
    print(f"fetching {URL} …")
    html = urllib.request.urlopen(URL, timeout=120).read().decode("utf-8", "replace")
    CACHE.write_text(html, encoding="utf-8")
    return html


def main() -> None:
    soup = BeautifulSoup(load_html(), "html.parser")
    sections: dict[str, dict] = {}
    for path_span in soup.select("span.property-path"):
        a = path_span.find("a", href=True)
        code = path_span.find("code")
        if not a or not code:
            continue
        anchor = a["href"].lstrip("#")
        if "_" not in anchor:
            continue
        section = anchor.split("_", 1)[0]
        prop = code.get_text(strip=True)
        row = path_span.find_parent("tr")
        row_text = re.sub(r"\s+", " ", row.get_text(" ", strip=True)) if row else prop
        sec = sections.setdefault(section, {"seen": set(), "properties": []})
        if prop not in sec["seen"]:
            sec["seen"].add(prop)
            sec["properties"].append({"anchor": anchor, "text": row_text})

    OUT.parent.mkdir(parents=True, exist_ok=True)
    total_props = 0
    with OUT.open("w", encoding="utf-8") as f:
        for section, sec in sorted(sections.items()):
            title = section.replace("quarkus-", "").replace("-", " ")
            f.write(
                json.dumps(
                    {
                        "section": section,
                        "title": title,
                        "url": URL,
                        "properties": sec["properties"],
                    },
                    ensure_ascii=False,
                )
                + "\n"
            )
            total_props += len(sec["properties"])
    print(f"wrote {len(sections)} sections / {total_props} properties (per-property chunks) → {OUT}")


if __name__ == "__main__":
    main()
