package com.devrag.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FolgerXmlCorpusSourceTest {

    @Test
    void loadsEditorialDescriptions_taggingCharacterBlurbsForFilterMatch(@TempDir Path dir)
            throws IOException {
        // No .xml plays in the dir — just the descriptions, so load() returns exactly the blurbs.
        Files.writeString(
                dir.resolve("descriptions.yaml"),
                """
                - scope: author
                  title: "About William Shakespeare"
                  source: "https://www.folger.edu/explore/shakespeare-basics/"
                  text: "William Shakespeare was an English playwright."
                - scope: character
                  play: "Othello"
                  character: "Iago"
                  title: "Iago (character)"
                  source: "https://www.folger.edu/explore/shakespeares-works/othello/"
                  text: "Iago is Othello's ensign and the villain of the play."
                """,
                StandardCharsets.UTF_8);

        var docs = new FolgerXmlCorpusSource(dir).load();

        assertThat(docs).hasSize(2);
        var iago =
                docs.stream()
                        .filter(d -> "Iago (character)".equals(d.metadata().get("title")))
                        .findFirst()
                        .orElseThrow();
        // character is uppercased, so a character-filtered drama query still retrieves the blurb.
        assertThat(iago.metadata())
                .containsEntry("character", "IAGO")
                .containsEntry("play", "Othello")
                .containsEntry("line_type", "description")
                .containsEntry("sensitivity", "low");
        assertThat((String) iago.metadata().get("source")).contains("folger.edu");
        assertThat((String) iago.metadata().get("file_path")).startsWith("descriptions#");
        assertThat(iago.text()).contains("Iago");
        // The author blurb carries neither character nor play (found semantically, not by filter).
        var author =
                docs.stream()
                        .filter(d -> !d.metadata().containsKey("character"))
                        .findFirst()
                        .orElseThrow();
        assertThat(author.metadata()).doesNotContainKey("character").doesNotContainKey("play");
        assertThat(author.text()).contains("Shakespeare");
    }
}
