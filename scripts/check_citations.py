#!/usr/bin/env python3
"""Deterministic Shakespeare citation checker — a standalone mirror of the committed
backend eval (com.devrag.eval.ShakespeareMetrics + FtlnIndex). No LLM, no dependencies.
Run from the repo root.

  python3 scripts/check_citations.py
      Verify EVERY golden (play, FTLN, expectedQuote) in docs/eval/shakespeare.yaml is an
      exact, real line at its claimed FTLN in the committed Folger TEI (data/folger/*.xml).

  python3 scripts/check_citations.py --selftest
      Prove the checker can FAIL, not just pass: positive + negative controls on the real
      text (right line -> ok; wrong FTLN / fabricated quote / wrong play -> rejected).
      Exits non-zero if any control misbehaves.

  python3 scripts/check_citations.py --show "Hamlet" 531
      Print the exact speech the parser extracted for a (play, FTLN) so you can eyeball it.

  python3 scripts/check_citations.py "Hamlet" 531 "to thine own self be true"
      Check ONE citation (e.g. one a live answer returned) for hallucination.

Algorithm (identical to ShakespeareMetrics):
  1. Ground truth: parse data/folger/*.xml into (play, FTLN) -> canonical speech text, taking
     each <sp>'s first <milestone unit="ftln"> and its <w>/<c>/<pc> leaf text (never <speaker>).
  2. Normalize to WORDS: lowercase, collapse every non-alphanumeric run to one space.
  3. citation-acc = quote-words are a substring of the speech-words at the CITED (play, FTLN).
     quote-real   = quote-words appear in ANY speech of the play.
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

FOLGER_DIR = "data/folger"
GOLDEN = "docs/eval/shakespeare.yaml"
XML_ID = "{http://www.w3.org/XML/1998/namespace}id"


def words(s):  # ShakespeareMetrics.words
    return re.sub(r"[^a-z0-9]+", " ", s.lower()).strip()


def norm_play(p):  # FtlnIndex.norm
    return re.sub(r"\s+", " ", p.lower().replace("’", "'").replace("‘", "'")).strip()


def local(tag):
    return tag.rsplit("}", 1)[-1]


def _ftln_of(sp):
    for m in sp.iter():
        if local(m.tag) == "milestone" and m.get("unit") == "ftln":
            try:
                return int((m.get(XML_ID) or "").rsplit("-", 1)[-1])
            except ValueError:
                return None
    return None


def _collect_words(e, in_speaker, parts):  # <w>/<c>/<pc> leaf text, never inside <speaker>
    insp = in_speaker or local(e.tag) == "speaker"
    if local(e.tag) in ("w", "c", "pc") and not insp and e.text:
        parts.append(e.text)
    for c in e:
        _collect_words(c, insp, parts)


def _cast_of(root):  # <person xml:id> -> first <name> text, mirroring FolgerTeiParser's castList
    cast = {}

    def walk(e, person):
        tag = local(e.tag)
        if tag == "person":
            person = e.get(XML_ID)
        elif tag == "name" and person and person not in cast:
            txt = "".join(e.itertext()).strip()
            if txt:
                cast[person] = txt
        for c in e:
            walk(c, person)

    walk(root, None)
    return cast


def _character_of(sp, cast):  # who-id -> cast name (or derived), uppercased — the FilterSpec axis
    who = sp.get("who")
    if not who:
        return None
    first = who.strip().split()[0]
    idv = first[1:] if first.startswith("#") else first
    us = idv.rfind("_")
    derived = (idv[:us] if us > 0 else idv).replace("_", " ")  # deriveName: drop _PlayCode
    return cast.get(idv, derived).upper()


def parse_play(path):
    root = ET.parse(path).getroot()
    title = next((e.text.strip() for e in root.iter() if local(e.tag) == "title" and e.text), "?")
    cast = _cast_of(root)
    speeches, speakers = {}, {}
    for sp in (e for e in root.iter() if local(e.tag) == "sp"):
        ftln = _ftln_of(sp)
        if ftln is None:
            continue
        parts = []
        _collect_words(sp, False, parts)
        body = words("".join(parts).strip())
        if body:
            speeches[ftln] = body
            speakers[ftln] = _character_of(sp, cast)
    return norm_play(title), speeches, speakers


def build_index():
    idx, spk = {}, {}
    for f in sorted(glob.glob(os.path.join(FOLGER_DIR, "*.xml"))):
        play, speeches, speakers = parse_play(f)
        idx[play] = speeches
        spk[play] = speakers
    return idx, spk


def speech_at(idx, play, ftln):
    return idx.get(norm_play(play), {}).get(ftln)


def speaker_at(spk, play, ftln):
    return spk.get(norm_play(play), {}).get(ftln)


def citation_acc(idx, play, ftln, quote):
    q, s = words(quote), speech_at(idx, play, ftln)
    return bool(q and s and q in s)


def quote_real(idx, play, quote):
    q = words(quote)
    return bool(q) and any(q in s for s in idx.get(norm_play(play), {}).values())


def find_ftlns(idx, play, quote):
    """Speech-head FTLNs whose canonical text contains the quote — for authoring golden rows."""
    q = words(quote)
    return sorted(f for f, s in idx.get(norm_play(play), {}).items() if q and q in s)


def load_golden(path):
    recs, cur = [], None
    for line in open(path, encoding="utf-8"):
        if re.match(r"\s*-\s*question:", line):
            if cur:
                recs.append(cur)
            cur = {}
        m = re.match(r"\s*(question|play|goldenFtln|expectedQuote):(.+)$", line)
        if m and cur is not None:
            cur[m.group(1)] = m.group(2).strip().strip('"')
    if cur:
        recs.append(cur)
    return recs


def run_verify(idx):
    golden = load_golden(GOLDEN)
    bad = 0
    for g in golden:
        play, ftln, quote = g["play"], int(g["goldenFtln"]), g["expectedQuote"]
        if not (citation_acc(idx, play, ftln, quote) and quote_real(idx, play, quote)):
            bad += 1
            print(f"FAIL  {play} FTLN {ftln}  {quote!r}")
    counts = ", ".join(f"{p}:{len(s)}" for p, s in sorted(idx.items()))
    print(f"speeches per play -> {counts}")
    print(f"\n{len(idx)} plays, {len(golden)} golden citations checked, {bad} failed.")
    print("PASS: every golden citation is an exact, real line at its claimed FTLN." if bad == 0 else "SOME FAILED (above).")
    return 0 if bad == 0 else 1


def run_selftest(idx):
    # (label, expected, actual) — real data, mirroring ShakespeareMetricsTest's controls.
    P, F = "Hamlet", 531  # Polonius: "...to thine own self be true"
    real = "to thine own self be true"
    controls = [
        ("real line at right FTLN -> accurate", True, citation_acc(idx, P, F, real)),
        ("real line at WRONG FTLN (1762) -> rejected", False, citation_acc(idx, P, 1762, real)),
        ("fabricated quote at right FTLN -> rejected", False, citation_acc(idx, P, F, "the cat sat on the mat")),
        ("real line, WRONG play (Macbeth) -> rejected", False, quote_real(idx, "Macbeth", real)),
        ("real line is real somewhere in play", True, quote_real(idx, P, real)),
        ("fabricated quote is not real", False, quote_real(idx, P, "the cat sat on the mat")),
        ("all-punctuation quote guarded -> false", False, quote_real(idx, P, "—!!!—")),
        ("word-level: extra '!' still matches", True, quote_real(idx, P, real + "!")),
    ]
    ok = True
    for label, expected, actual in controls:
        good = expected == actual
        ok = ok and good
        print(f"  [{'ok' if good else 'BROKEN'}] expected={str(expected):5} got={str(actual):5}  {label}")
    print("\nSELFTEST PASS — the checker rejects wrong/fabricated citations and accepts real ones."
          if ok else "\nSELFTEST FAILED — do not trust the checker.")
    return 0 if ok else 1


def main():
    a = sys.argv[1:]
    idx, spk = build_index()
    if a[:1] == ["--selftest"]:
        return run_selftest(idx)
    if a[:1] == ["--show"] and len(a) >= 3:
        play, ftln = a[1], int(a[2])
        print(f"{play} FTLN {ftln} (character={speaker_at(spk, play, ftln)!r}) ->")
        print(f"  {speech_at(idx, play, ftln)!r}")
        return 0
    if a[:1] == ["--speaker"] and len(a) >= 3:  # the exact `character` filter value for a golden row
        play, ftln = a[1], int(a[2])
        print(f"{play} FTLN {ftln} -> character={speaker_at(spk, play, ftln)!r}")
        return 0
    if a[:1] == ["--find"] and len(a) >= 3:
        play, quote = a[1], a[2]
        hits = find_ftlns(idx, play, quote)
        print(f"{play}: {quote!r} -> speech-head FTLN(s) {hits or 'NONE (not a verbatim line)'}")
        return 0
    if len(a) >= 3:
        play, ftln, quote = a[0], int(a[1]), a[2]
        print(f"play={play!r} ftln={ftln} quote={quote!r}")
        print(f"  quote-real   : {quote_real(idx, play, quote)}")
        print(f"  citation-acc : {citation_acc(idx, play, ftln, quote)}   <- exact & not hallucinated")
        return 0
    return run_verify(idx)


if __name__ == "__main__":
    sys.exit(main())
