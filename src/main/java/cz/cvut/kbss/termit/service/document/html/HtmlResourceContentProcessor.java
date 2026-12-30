package cz.cvut.kbss.termit.service.document.html;

import org.jsoup.nodes.Document;

import jakarta.annotation.Nonnull;

/** Processes HTML document content. */
public interface HtmlResourceContentProcessor {

    /**
     * Processes the specified content.
     *
     * <p>The content is changed in place.
     *
     * @param content Content to process
     */
    void process(@Nonnull Document content);
}
