package com.devrag.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class FolgerTeiParserTest {

    // Minimal TEI mirroring the real Folger shape: namespaced root, titleStmt title, a cast person
    // with a display <name>, an act/scene, a standalone <stage>, and a speech whose dialogue lives
    // in <w>/<c>/<pc> leaves under <ab> (the <speaker> label must be excluded).
    private static final String SAMPLE =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <TEI xmlns="http://www.tei-c.org/ns/1.0">
            <teiHeader><fileDesc><titleStmt><title>Hamlet</title></titleStmt></fileDesc>
            <profileDesc><particDesc><listPerson>
            <person xml:id="Hamlet_Ham"><persName><name>Hamlet</name></persName></person>
            </listPerson></particDesc></profileDesc></teiHeader>
            <text><body>
            <div1 type="act" n="3"><div2 type="scene" n="1">
            <stage xml:id="stg-1" type="entrance" who="#Hamlet_Ham"><w>Enter</w><c> </c><w>Hamlet</w></stage>
            <sp xml:id="sp-100" who="#Hamlet_Ham">
            <speaker xml:id="spk-1"><w>HAMLET</w></speaker>
            <ab xml:id="ab-1">
            <milestone unit="ftln" xml:id="ftln-1710" n="3.1.64"/>
            <w xml:id="w1">To</w><c> </c>
            <w xml:id="w2">be</w><pc>,</pc><c> </c>
            <w xml:id="w3">or</w><c> </c>
            <w xml:id="w4">not</w><c> </c>
            <w xml:id="w5">to</w><c> </c>
            <w xml:id="w6">be</w><pc>.</pc>
            </ab>
            </sp>
            </div2></div1>
            </body></text>
            </TEI>
            """;

    private List<RawCorpusDocument> parse() {
        return new FolgerTeiParser()
                .parse(
                        new ByteArrayInputStream(SAMPLE.getBytes(StandardCharsets.UTF_8)),
                        "sample.xml");
    }

    @Test
    void emitsOneDocPerSpeechPlusStandaloneStage() {
        assertThat(parse()).hasSize(2);
    }

    @Test
    void parsesDialogueSpeechWithMetadata() {
        var dialogue =
                parse().stream()
                        .filter(d -> "dialogue".equals(d.metadata().get("line_type")))
                        .findFirst()
                        .orElseThrow();

        // <w>/<c>/<pc> joined in order; the <speaker> label is NOT in the text.
        assertThat(dialogue.text()).isEqualTo("To be, or not to be.");
        assertThat(dialogue.metadata())
                .containsEntry("character", "HAMLET")
                .containsEntry("act", "3")
                .containsEntry("scene", "1")
                .containsEntry("play", "Hamlet")
                .containsEntry("ftln_start", 1710)
                .containsEntry("sensitivity", "low")
                .containsEntry("file_path", "sample.xml#sp-100")
                .containsEntry("title", "Hamlet — Hamlet (3.1)")
                // Single line → one index entry at offset 0 (the line's locator).
                .containsEntry("line_index", "0:3.1.64");
        // Per-line Folger deep link from the speech-head locator n="3.1.64".
        assertThat((String) dialogue.metadata().get("source"))
                .isEqualTo(
                        "https://www.folger.edu/explore/shakespeares-works/hamlet/read/3/1/#line-3.1.64");
    }

    @Test
    void buildsPerLineIndexWithAscendingOffsets() {
        // A 2-line speech: line 1 "Alpha beta." (offset 0), line 2 "Gamma." (offset 11).
        var tei =
                """
                <?xml version="1.0" encoding="utf-8"?>
                <TEI xmlns="http://www.tei-c.org/ns/1.0">
                <teiHeader><fileDesc><titleStmt><title>Hamlet</title></titleStmt></fileDesc></teiHeader>
                <text><body><div1 type="act" n="1"><div2 type="scene" n="2">
                <sp xml:id="sp-200" who="#Hamlet_Ham"><speaker><w>HAMLET</w></speaker><ab>
                <milestone unit="ftln" xml:id="ftln-2000" n="1.2.10"/>
                <w>Alpha</w><c> </c><w>beta</w><pc>.</pc>
                <milestone unit="ftln" xml:id="ftln-2001" n="1.2.11"/>
                <w>Gamma</w><pc>.</pc>
                </ab></sp>
                </div2></div1></body></text></TEI>
                """;
        var docs =
                new FolgerTeiParser()
                        .parse(
                                new ByteArrayInputStream(tei.getBytes(StandardCharsets.UTF_8)),
                                "s.xml");

        var sp =
                docs.stream()
                        .filter(d -> d.metadata().containsKey("ftln_start"))
                        .findFirst()
                        .orElseThrow();
        assertThat(sp.text()).isEqualTo("Alpha beta.Gamma.");
        // Offsets into the speech body: "Alpha beta." is 11 chars → line 2 begins at 11.
        assertThat(sp.metadata()).containsEntry("line_index", "0:1.2.10;11:1.2.11");
    }

    @Test
    void parsesStandaloneStageDirectionWithoutCharacterOrFtln() {
        var stage =
                parse().stream()
                        .filter(d -> "stage_direction".equals(d.metadata().get("line_type")))
                        .findFirst()
                        .orElseThrow();

        assertThat(stage.text()).isEqualTo("Enter Hamlet");
        assertThat(stage.metadata())
                .containsEntry("file_path", "sample.xml#stg-1")
                .doesNotContainKey("character")
                .doesNotContainKey("ftln_start");
    }
}
