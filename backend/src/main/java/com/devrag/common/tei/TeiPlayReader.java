package com.devrag.common.tei;

import java.io.InputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Namespace-aware StAX reader for a Folger Digital Texts TEI play, shared by the ingest parser and
 * the eval FTLN index (the {@code common :: tei} byte-identity contract) — both extract speech text
 * here, or the citation metrics drift against a differently-chunked corpus. Drives {@link TeiWalk},
 * which owns the element-by-element state machine.
 *
 * <p>Real TEI shape (verified against {@code Ham.xml}): acts are {@code <div1 type="act" n>} (or
 * {@code <div type="act">}), scenes {@code <div2 type="scene" n>}; a speech is {@code <sp
 * who="#Hamlet_Ham">} whose dialogue lives in {@code <w>/<c>/<pc>} leaves, prefixed by its first
 * {@code <milestone unit="ftln" xml:id="ftln-NNNN">} (the citable Folger Through Line Number).
 */
public final class TeiPlayReader {

    private TeiPlayReader() {}

    public static TeiPlay read(InputStream in) {
        try {
            var r = newReader(in);
            var walk = new TeiWalk();
            while (r.hasNext()) {
                walk.accept(r, r.next());
            }
            r.close();
            return walk.toPlay();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("Failed to parse Folger TEI", e);
        }
    }

    private static XMLStreamReader newReader(InputStream in) throws XMLStreamException {
        var factory = XMLInputFactory.newInstance();
        // XXE hardening: no DTDs, no external entities (Folger files declare neither).
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory.createXMLStreamReader(in);
    }
}
