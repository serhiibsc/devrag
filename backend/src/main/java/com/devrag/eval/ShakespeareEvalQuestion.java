package com.devrag.eval;

import org.jspecify.annotations.Nullable;

/**
 * One Shakespeare golden-set entry (ADR-017 §C). Field names match {@code shakespeare.yaml} keys so
 * Jackson 3 record deserialization needs no {@code @JsonProperty}.
 *
 * @param question the natural-language question put to each arm
 * @param play the play (TEI title, e.g. "Hamlet") — required to disambiguate the FTLN, which
 *     restarts at 1 in every play
 * @param character the speaker as stored in metadata (uppercased, e.g. "HAMLET", "LADY MACBETH") —
 *     the {@code FilterSpec.character} axis the RAG arm filters on (a real drama workflow: the UI
 *     user picks the speaker). Nullable for an unfiltered question.
 * @param goldenFtln the Folger Through Line Number whose speech answers it (the speech-head FTLN)
 * @param expectedQuote optional verbatim span the answer should quote (drives exact-quote fidelity)
 */
public record ShakespeareEvalQuestion(
        String question,
        String play,
        @Nullable String character,
        int goldenFtln,
        @Nullable String expectedQuote) {}
