package cz.cvut.kbss.termit.service.document.html;

import cz.cvut.kbss.termit.service.document.ResourceRetrievalSpecification;
import cz.cvut.kbss.termit.util.TypeAwareByteArrayResource;
import cz.cvut.kbss.termit.util.TypeAwareResource;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.annotation.Nonnull;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/** Processes the content of an HTML resource retrieved by client. */
public class RetrievedHtmlResourceModifier {

    private static final Logger LOG = LoggerFactory.getLogger(RetrievedHtmlResourceModifier.class);

    /**
     * Processes the content of the specified resource based on the specified retrieval specification.
     *
     * @param resource Resource to process
     * @param retrievalSpecification Retrieval specification configuring the processing
     * @return The processed resource
     */
    @Nonnull
    public TypeAwareResource processContent(
            @Nonnull TypeAwareResource resource, @Nonnull ResourceRetrievalSpecification retrievalSpecification) {
        if (!retrievalSpecification.withoutUnconfirmedOccurrences()
                && !retrievalSpecification.withTermOccurrenceStyles()) {
            return resource;
        }
        try {
            final org.jsoup.nodes.Document doc =
                    Jsoup.parse(resource.getInputStream(), StandardCharsets.UTF_8.name(), "");
            doc.outputSettings().prettyPrint(false);
            if (retrievalSpecification.withoutUnconfirmedOccurrences()) {
                LOG.trace("Removing unconfirmed occurrences from file {}.", resource.getFilename());
                new UnconfirmedTermOccurrenceRemover().process(doc);
            }
            if (retrievalSpecification.withTermOccurrenceStyles()) {
                LOG.trace("Adding term occurrence highlight styles to file {}.", resource.getFilename());
                new TermOccurrenceHighlightStylesAdder().process(doc);
            }
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out));
            writer.write(doc.toString()); // Write modified HTML to output stream
            writer.close();
            return new TypeAwareByteArrayResource(
                    out.toByteArray(),
                    resource.getMediaType().orElse(null),
                    resource.getFileExtension().orElse(null));
        } catch (IOException e) {
            LOG.error("Unable to process resource content. Returning unprocessed version.", e);
            return resource;
        }
    }
}
