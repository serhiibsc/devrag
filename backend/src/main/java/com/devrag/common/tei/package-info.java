/**
 * TEI play-reading primitive shared by ingestion and the eval harness: one namespace-aware StAX
 * walker that materializes a Folger Digital Texts play into speeches, stage directions, and
 * per-line FTLN anchors. Exposed as the {@code common :: tei} named interface so the ingest parser
 * ({@code FolgerTeiParser}) and the eval ground-truth index ({@code FtlnIndex}) extract speech text
 * from the SAME walker — extraction MUST be byte-identical in both or the citation metrics silently
 * drift against a corpus chunked differently (mirrors the {@code common :: sparse} byte-identity
 * contract).
 */
@org.springframework.modulith.NamedInterface("tei")
@NullMarked
package com.devrag.common.tei;

import org.jspecify.annotations.NullMarked;
