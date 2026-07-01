#!/usr/bin/env python3
"""Prepare the Quarkus config-reference corpus data (the config-default gap).

The Quarkus config default-value tables are generated at build time and are NOT in a git clone, so
the AsciiDoc corpus can't answer "what's the default of quarkus.http.port?". quarkus.io renders them
on the all-config page; this script fetches that page and groups the ~5000 properties by extension
(~130 sections), writing one JSON doc per extension to `data/quarkus-config/config-reference.jsonl`.
Each doc carries a `properties` array — one entry PER PROPERTY (its own `anchor` + `text`) — so
`QuarkusConfigDocsSource` can emit one `DocSection` per property and the `Chunker` produces one
chunk per property. A per-property chunk is a 100%-signal embedding ("quarkus.http.port … 8080"),
so a precise "default of X" query ranks the right chunk #1 instead of a diluted 400-property blob.
`source` is the fragment-less base URL; the Chunker appends `#<property-anchor>` per chunk.

Regenerate:  python3 scripts/build_quarkus_config.py
(uses a cached /tmp copy if present; pass --refetch to force a fresh download).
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
        anchor = a["href"].lstrip("#")  # per-property, e.g. quarkus-vertx-http_quarkus-http-port
        if "_" not in anchor:
            continue
        section = anchor.split("_", 1)[0]  # e.g. quarkus-vertx-http
        prop = code.get_text(strip=True)
        row = path_span.find_parent("tr")
        # Row text carries name + type + default (${prop:default}) + description; collapse whitespace.
        row_text = re.sub(r"\s+", " ", row.get_text(" ", strip=True)) if row else prop
        sec = sections.setdefault(section, {"seen": set(), "properties": []})
        if prop not in sec["seen"]:
            sec["seen"].add(prop)
            # One entry per property: its own deep-link anchor + self-contained row text.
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
                        "url": URL,  # fragment-less base; per-property anchors live on each property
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
