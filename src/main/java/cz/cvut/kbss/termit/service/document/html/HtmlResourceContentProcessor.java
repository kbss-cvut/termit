package cz.cvut.kbss.termit.service.document.html;

import jakarta.annotation.Nonnull;
import org.jsoup.nodes.Document;

/**
 * Processes HTML document content.
 */
public interface HtmlResourceContentProcessor {

    /**
     * Processes the specified content.
     * <p>
     * The content is changed in place.
     *
     * @param content Content to process
     */
    void process(@Nonnull Document content);
}
