package com.devrag.common.tei;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class TeiPlayReaderTest {

    // Minimal TEI mirroring the real Folger shape: namespaced root, titleStmt title, a cast person
    // with a display <name>, an act/scene, a standalone <stage>, and a speech whose dialogue lives
    // in
    // <w>/<c>/<pc> leaves under <ab> (the <speaker> label must be excluded).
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

    private static TeiPlay read(String tei) {
        return TeiPlayReader.read(new ByteArrayInputStream(tei.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void capturesTitleCastAndNodesInDocumentOrder() {
        var play = read(SAMPLE);
        assertThat(play.title()).isEqualTo("Hamlet");
        assertThat(play.cast()).containsEntry("Hamlet_Ham", "Hamlet");
        // The standalone stage precedes the speech in document order.
        assertThat(play.nodes()).hasSize(2);
        assertThat(play.nodes().get(0)).isInstanceOf(TeiStage.class);
        assertThat(play.nodes().get(1)).isInstanceOf(TeiSpeech.class);
    }

    @Test
    void speechCarriesStrippedTextHeadAnchorAndActScene() {
        var sp = (TeiSpeech) read(SAMPLE).nodes().get(1);
        // <w>/<c>/<pc> joined in order; the <speaker> label is NOT in the text.
        assertThat(sp.text()).isEqualTo("To be, or not to be.");
        assertThat(sp.id()).isEqualTo("sp-100");
        assertThat(sp.who()).isEqualTo("#Hamlet_Ham");
        assertThat(sp.headFtln()).isEqualTo(1710);
        assertThat(sp.headLoc()).isEqualTo("3.1.64");
        assertThat(sp.act()).isEqualTo("3");
        assertThat(sp.scene()).isEqualTo("1");
        // Single line → one index entry at offset 0 (the line's locator).
        assertThat(sp.lines()).containsExactly(new TeiLine(0, "3.1.64"));
    }

    @Test
    void standaloneStageHasNoFtlnOrCharacter() {
        var stage = (TeiStage) read(SAMPLE).nodes().get(0);
        assertThat(stage.text()).isEqualTo("Enter Hamlet");
        assertThat(stage.id()).isEqualTo("stg-1");
        assertThat(stage.act()).isEqualTo("3");
        assertThat(stage.scene()).isEqualTo("1");
    }

    @Test
    void multiLineSpeechShiftsOffsetsToStrippedBody() {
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
        var sp = (TeiSpeech) read(tei).nodes().get(0);
        assertThat(sp.text()).isEqualTo("Alpha beta.Gamma.");
        // "Alpha beta." is 11 chars → line 2 begins at offset 11.
        assertThat(sp.lines()).containsExactly(new TeiLine(0, "1.2.10"), new TeiLine(11, "1.2.11"));
    }
}
