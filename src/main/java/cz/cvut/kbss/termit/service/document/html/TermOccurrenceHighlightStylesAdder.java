package cz.cvut.kbss.termit.service.document.html;

import jakarta.annotation.Nonnull;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * Adds CSS styles highlighting term occurrences in HTML.
 */
public class TermOccurrenceHighlightStylesAdder implements HtmlResourceContentProcessor {

    private static final String STYLESHEET = "term-occurrence-highlights.css";

    @Override
    public void process(@Nonnull Document content) {
        try (var input = new ClassPathResource(STYLESHEET).getInputStream()) {
            final String css = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            content.head().appendElement("style").appendChild(new DataNode(css));
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + STYLESHEET, e);
        }
    }
}
