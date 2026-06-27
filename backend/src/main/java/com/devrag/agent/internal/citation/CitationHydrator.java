package com.devrag.agent.internal.citation;

import static org.apache.commons.collections4.CollectionUtils.isEmpty;

import com.devrag.agent.RagRetrievalProperties;
import com.devrag.common.Citation;
import java.util.LinkedHashSet;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class CitationHydrator {

    private final int snippetMaxChars;

    public CitationHydrator(RagRetrievalProperties props) {
        this.snippetMaxChars = props.snippetMaxChars();
    }

    public List<Citation> hydrate(List<Integer> indices, List<Document> documents) {
        if (isEmpty(indices)) {
            return List.of();
        }

        var seen = new LinkedHashSet<Integer>();
        for (int idx : indices) {
            // citedSourceIndices are 1-based (see prompts/rag-system.md and RagConfiguration).
            if (idx < 1 || idx > documents.size()) {
                log.warn(
                        "citedSourceIndex {} out of range (1-{}), dropping", idx, documents.size());
            } else {
                seen.add(idx);
            }
        }

        return seen.stream()
                .map(
                        idx -> {
                            var doc = documents.get(idx - 1);
                            var meta = doc.getMetadata();
                            return new Citation(
                                    idx,
                                    (String) meta.getOrDefault("title", "Quarkus Documentation"),
                                    (String) meta.getOrDefault("file_path", ""),
                                    (String) meta.getOrDefault("source", ""),
                                    snippet(doc.getText()),
                                    doc.getScore() != null ? doc.getScore() : 0.0);
                        })
                .toList();
    }

    private String snippet(@Nullable String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= snippetMaxChars
                ? text
                : text.substring(0, snippetMaxChars) + "... (truncated)";
    }
}
