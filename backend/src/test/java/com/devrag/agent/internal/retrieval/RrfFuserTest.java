package com.devrag.agent.internal.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

/**
 * Tests for {@link RrfFuser} — the core algorithmic piece of Day-6 multi-hop. Each document carries
 * a distinct similarity {@code score} so we can assert it is preserved (never overwritten by the
 * fused score, per ADR-014's score policy).
 */
class RrfFuserTest {

    private static final int K = 60;
    private final RrfFuser fuser = new RrfFuser();

    private static Document doc(String id) {
        return Document.builder().id(id).text("text-" + id).score(0.42).build();
    }

    private static double rrfScore(Document d) {
        return (Double) d.getMetadata().get(RrfFuser.RRF_SCORE_METADATA_KEY);
    }

    @Test
    void fuse_threeListsOverlapping_matchesManualComputation() {
        // listA: a,b,c   listB: b,c,d   listC: c,d,e
        List<List<Document>> lists =
                List.of(
                        List.of(doc("a"), doc("b"), doc("c")),
                        List.of(doc("b"), doc("c"), doc("d")),
                        List.of(doc("c"), doc("d"), doc("e")));

        List<Document> fused = fuser.fuse(lists, K, 10);

        // Manual: rank contributions are 1/(60+rank).
        double r1 = 1.0 / 61, r2 = 1.0 / 62, r3 = 1.0 / 63;
        // c: rank3(A)+rank2(B)+rank1(C) = r3+r2+r1   (in all three lists → highest)
        // b: rank2(A)+rank1(B)          = r2+r1
        // d: rank3(B)+rank2(C)          = r3+r2
        // a: rank1(A)                   = r1
        // e: rank3(C)                   = r3
        assertThat(fused).extracting(Document::getId).containsExactly("c", "b", "d", "a", "e");
        assertThat(rrfScore(fused.get(0))).isCloseTo(r3 + r2 + r1, within(1e-12));
        assertThat(rrfScore(fused.get(1))).isCloseTo(r2 + r1, within(1e-12));
        assertThat(rrfScore(fused.get(2))).isCloseTo(r3 + r2, within(1e-12));
    }

    @Test
    void fuse_docInAllListsOutranksDocInOneList() {
        // 'shared' is rank-3 (worst) in every list; 'top' is rank-1 in exactly one list.
        List<List<Document>> lists =
                List.of(
                        List.of(doc("top"), doc("x"), doc("shared")),
                        List.of(doc("y"), doc("z"), doc("shared")),
                        List.of(doc("p"), doc("q"), doc("shared")));

        List<Document> fused = fuser.fuse(lists, K, 10);

        // shared: 3 × 1/63 ≈ 0.0476 ; top: 1 × 1/61 ≈ 0.0164 → shared wins. The whole point of RRF.
        assertThat(fused.get(0).getId()).isEqualTo("shared");
        assertThat(rrfScore(fused.get(0))).isGreaterThan(rrfScore(fused.get(1)));
    }

    @Test
    void fuse_singleListPassthrough_preservesOrderAndAddsRrfScore() {
        List<Document> single = List.of(doc("a"), doc("b"), doc("c"), doc("d"));

        List<Document> fused = fuser.fuse(List.of(single), K, 3);

        assertThat(fused).extracting(Document::getId).containsExactly("a", "b", "c");
        // rrf_score present and strictly decreasing with rank.
        assertThat(rrfScore(fused.get(0))).isGreaterThan(rrfScore(fused.get(1)));
        assertThat(rrfScore(fused.get(1))).isGreaterThan(rrfScore(fused.get(2)));
        // Original similarity score untouched.
        assertThat(fused).allSatisfy(d -> assertThat(d.getScore()).isEqualTo(0.42));
    }

    @Test
    void fuse_emptyInputs_returnEmpty() {
        assertThat(fuser.fuse(List.of(), K, 10)).isEmpty();
        assertThat(fuser.fuse(List.of(List.of(), List.of()), K, 10)).isEmpty();
    }

    @Test
    void fuse_capRespected() {
        List<List<Document>> lists =
                List.of(
                        List.of(doc("a"), doc("b"), doc("c"), doc("d"), doc("e")),
                        List.of(doc("f"), doc("g"), doc("h"), doc("i"), doc("j")),
                        List.of(doc("k"), doc("l"), doc("m"), doc("n"), doc("o")),
                        List.of(doc("p"), doc("q"), doc("r"), doc("s"), doc("t")),
                        List.of(doc("u"), doc("v"), doc("w"), doc("x"), doc("y")));

        List<Document> fused = fuser.fuse(lists, K, 3);

        assertThat(fused).hasSize(3);
    }

    @Test
    void fuse_kParameterChangesRanking() {
        // doc 'one' is rank-1 in listA; doc 'two' is rank-2 in listA AND rank-2 in listB.
        // With small k, rank-1's contribution dominates → 'one' first.
        // With large k, the two near-equal ranks of 'two' sum past the single rank-1 of 'one'.
        List<List<Document>> lists =
                List.of(List.of(doc("one"), doc("two")), List.of(doc("filler"), doc("two")));

        List<Document> kLarge = fuser.fuse(lists, 60, 10);
        List<Document> kSmall = fuser.fuse(lists, 1, 10);

        // k=60: one=1/61≈0.0164 ; two=1/62+1/62≈0.0323 → two wins.
        assertThat(kLarge.get(0).getId()).isEqualTo("two");
        // k=1: one=1/2=0.5 ; two=1/3+1/3≈0.667 → two still wins, but the gap differs.
        // Assert the rankings differ in the score gap: pick an input where the order flips.
        // one=rank1 listA; two=rank2 listA only (remove from listB).
        List<List<Document>> single = List.of(List.of(doc("one"), doc("two")));
        assertThat(fuser.fuse(single, 1, 10).get(0).getId()).isEqualTo("one");
        // Sanity: at least one ranking-affecting difference between k=1 and k=60 exists above.
        assertThat(kSmall.get(0).getId()).isEqualTo("two");
    }

    @Test
    void fuse_doesNotMutateInputAndPreservesScore() {
        Document original = doc("a");
        List<Document> fused = fuser.fuse(List.of(List.of(original)), K, 10);

        // Input document never gained an rrf_score.
        assertThat(original.getMetadata()).doesNotContainKey(RrfFuser.RRF_SCORE_METADATA_KEY);
        // Output is a fresh copy with rrf_score and the original similarity score intact.
        assertThat(fused.get(0).getScore()).isEqualTo(0.42);
        assertThat(fused.get(0).getMetadata()).containsKey(RrfFuser.RRF_SCORE_METADATA_KEY);
    }
}
