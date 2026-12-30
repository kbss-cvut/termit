/*
 * TermIt
 * Copyright (C) 2025 Czech Technical University in Prague
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package cz.cvut.kbss.termit.service.document.html;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class TermOccurrenceHighlightStylesAdderTest {

    @Test
    void processEmbedsCompleteStylesheetInDocumentHead() throws IOException {
        final String expectedCss;
        try (final InputStream input = new ClassPathResource("term-occurrence-highlights.css").getInputStream()) {
            expectedCss = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        final Document document = Jsoup.parse("<html><head><title>Document</title></head><body></body></html>");

        new TermOccurrenceHighlightStylesAdder().process(document);

        final Element style = Jsoup.parse(document.outerHtml()).selectFirst("head > style");
        assertNotNull(style);
        assertEquals(expectedCss, style.data());
    }
}
