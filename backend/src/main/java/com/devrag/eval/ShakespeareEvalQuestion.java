package com.devrag.eval;

import org.jspecify.annotations.Nullable;

/**
 * One Shakespeare golden-set entry. Field names match {@code shakespeare.yaml} keys so Jackson 3
 * record deserialization needs no {@code @JsonProperty}.
 *
 * @param question the natural-language question put to each arm
 * @param play the play (TEI title, e.g. "Hamlet") — disambiguates the FTLN, which restarts at 1 per
 *     play
 * @param character the speaker as stored in metadata (uppercased, e.g. "HAMLET") — the {@code
 *     FilterSpec.character} axis the RAG arm filters on; nullable for an unfiltered question
 * @param goldenFtln the Folger Through Line Number whose speech answers it (the speech-head FTLN)
 * @param expectedQuote optional verbatim span the answer should quote
 */
public record ShakespeareEvalQuestion(
        String question,
        String play,
        @Nullable String character,
        int goldenFtln,
        @Nullable String expectedQuote) {}
