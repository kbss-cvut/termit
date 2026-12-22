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
package cz.cvut.kbss.termit.util;

import cz.cvut.kbss.jopa.vocabulary.SKOS;
import org.eclipse.rdf4j.model.vocabulary.RDF4J;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Application-wide constants. */
public class Constants {

    /** Letters of the (English) alphabet. */
    public static final String LETTERS = "abcdefghijklmnopqrstuvwxyz";

    /** URL path to the application's REST API. */
    public static final String REST_MAPPING_PATH = "/rest";

    /**
     * Default page size.
     *
     * <p>Implemented as maximum integer so that a default page specification corresponds to a find all query.
     *
     * @see #DEFAULT_PAGE_SPEC
     */
    public static final int DEFAULT_PAGE_SIZE = Integer.MAX_VALUE;

    /**
     * Default page specification, corresponding to a find all query with no page specification.
     *
     * <p>I.e., the request asks for the first page (number = 0) and its size is {@link Integer#MAX_VALUE}.
     */
    public static final Pageable DEFAULT_PAGE_SPEC = PageRequest.ofSize(DEFAULT_PAGE_SIZE);

    /**
     * Path to directory containing queries used by the system.
     *
     * <p>The path should be relative to the classpath, so that queries from it can be loaded using
     * {@link ClassLoader#getResourceAsStream(String)}.
     */
    public static final String QUERY_DIRECTORY = "query";

    /**
     * Represents the X-Total-Count HTTP header used to convey the total number of items in paged or otherwise
     * restricted response.
     */
    public static final String X_TOTAL_COUNT_HEADER = "X-Total-Count";

    /** Score threshold for term occurrence. */
    public static final Double SCORE_THRESHOLD = 0.49;

    /**
     * Default identifier component for {@link cz.cvut.kbss.termit.model.resource.Document}.
     *
     * <p>This component is appended to the containing vocabulary identifier to form the document identifier.
     */
    public static final String DEFAULT_DOCUMENT_IRI_COMPONENT = "document";

    /**
     * Default language when none is specified in configuration.
     *
     * <p>Used mainly for resolving internationalized templates.
     */
    public static final String DEFAULT_LANGUAGE = "en";

    /**
     * CRON pattern for executing scheduled actions.
     *
     * <p>Indicates that the scheduled actions should be executed at 1:10 every day.
     */
    public static final String SCHEDULING_PATTERN = "0 1 1 * * ?";

    /**
     * Instant representing the Unix epoch.
     *
     * <p>Useful as a default minimum value for timestamp-based calculations.
     */
    public static final Instant EPOCH_TIMESTAMP = Instant.EPOCH;

    /**
     * Formatter for timestamps (for example, in asset snapshot identifiers).
     *
     * <p>It represents ISO instant string without separator dashes and colons truncated to seconds at the UTC timezone.
     */
    public static final DateTimeFormatter TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssX").withZone(ZoneId.of("UTC"));

    /** SKOS relationships between concepts from different concept schemes (glossaries). */
    public static final Set<URI> SKOS_CONCEPT_MATCH_RELATIONSHIPS = Stream.of(
                    SKOS.BROAD_MATCH, SKOS.EXACT_MATCH, SKOS.RELATED_MATCH)
            .map(URI::create)
            .collect(Collectors.toUnmodifiableSet());

    /** Relations between vocabularies that do not prevent vocabulary to be removed */
    public static final Set<URI> VOCABULARY_REMOVAL_IGNORED_RELATIONS = Stream.of(
                    Vocabulary.s_p_is_version_of,
                    Vocabulary.s_p_is_version_of_vocabulary,
                    Vocabulary.s_p_imports_vocabulary)
            .map(URI::create)
            .collect(Collectors.toUnmodifiableSet());

    /** Relations linking a snapshot to the asset it is a version of. */
    public static final Set<URI> IS_VERSION_OF_RELATIONS = Stream.of(
                    Vocabulary.s_p_is_version_of,
                    Vocabulary.s_p_is_version_of_vocabulary,
                    Vocabulary.s_p_is_version_of_term)
            .map(URI::create)
            .collect(Collectors.toUnmodifiableSet());

    /**
     * Labels of columns representing exported term attributes in various supported languages. TODO Replace with
     * constants loaded from attribute mapping properties files
     */
    public static final Map<String, List<String>> EXPORT_COLUMN_LABELS = Map.of(
            "cs",
            List.of(
                    "Identifikátor",
                    "Název",
                    "Synonyma",
                    "Vyhledávací texty",
                    "Definice",
                    "Doplňující poznámka",
                    "Typ",
                    "Zdroj",
                    "Nadřazené pojmy",
                    "Podřazené pojmy",
                    "Související pojmy",
                    "Externí související pojmy",
                    "Pojmy se stejným významem",
                    "Stav pojmu",
                    "Notace",
                    "Příklady",
                    "Reference"),
            DEFAULT_LANGUAGE,
            List.of(
                    "Identifier",
                    "Label",
                    "Synonyms",
                    "Search strings",
                    "Definition",
                    "Scope note",
                    "Type",
                    "Source",
                    "Parent terms",
                    "Sub terms",
                    "Related terms",
                    "Related match terms",
                    "Exact matches",
                    "State",
                    "Notation",
                    "Example",
                    "References"));

    /** the maximum amount of data to buffer when sending messages to a WebSocket session */
    public static final int WEBSOCKET_SEND_BUFFER_SIZE_LIMIT = Integer.MAX_VALUE;

    /**
     * Set the maximum time allowed in milliseconds after the WebSocket connection is established and before the first
     * sub-protocol message is received.
     */
    public static final int WEBSOCKET_TIME_TO_FIRST_MESSAGE = 15 * 1000 /* 15s */;

    /** Development Spring profile. */
    public static final String DEVELOPMENT_PROFILE = "development";

    /** Blank node prefix. */
    public static final String BNODE_PREFIX = "_:";

    /**
     * Separator used for SPARQL {@literal GROUP_CONCAT} aggregation.
     *
     * <p>Note that the same separator is used in the {@code fulltextsearchquery.rq}, so any changes here should be
     * reflected in that file as well.
     */
    public static final String GROUP_CONCAT_SEPARATOR = ";;;";

    /** Lucene index URI namespace */
    public static final String LUCENE_INSTANCE_NS = "http://www.ontotext.com/connectors/lucene/instance#";

    /** Prefix used for naming lucene connectors indexing labels. */
    public static final String LUCENE_CONNECTOR_LABEL_INDEX_PREFIX = LUCENE_INSTANCE_NS + "termit_labelIndex_";

    /** Prefix used for naming lucene connectors indexing definitions. */
    public static final String LUCENE_CONNECTOR_DEFCOM_INDEX_PREFIX = LUCENE_INSTANCE_NS + "termit_defcomIndex_";

    /**
     * Default SPARQL RDF4J repository graph
     *
     * @see RDF4J#NIL
     */
    public static final URI DEFAULT_GRAPH = URI.create(RDF4J.NIL.stringValue());

    private Constants() {
        throw new AssertionError();
    }

    /** Constants from the RDFa vocabulary. */
    public static final class RDFa {

        /** RDFa property attribute. */
        public static final String PROPERTY = "property";

        /** RDFa context identifier attribute. */
        public static final String ABOUT = "about";

        /** RDFa content attribute. */
        public static final String CONTENT = "content";

        /** RDFa type identifier attribute. */
        public static final String TYPE = "typeof";

        /** RDFa resource identifier. */
        public static final String RESOURCE = "resource";

        /** RDFa prefix attribute. */
        public static final String PREFIX = "prefix";

        private RDFa() {
            throw new AssertionError();
        }
    }

    /** Additional media types not covered by {@link org.springframework.http.MediaType}. */
    public static final class MediaType {
        /** Media type for .xlsx */
        public static final String EXCEL = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

        public static final String TURTLE = "text/turtle";
        public static final String RDF_XML = "application/rdf+xml";
        /**
         * JWT for access token. The JWT standard suggests to omit the {@code application/} prefix.
         *
         * @see <a href="https://datatracker.ietf.org/doc/html/rfc9068">RFC9068</a>
         */
        public static final String JWT_ACCESS_TOKEN = "AT+JWT";

        private MediaType() {
            throw new AssertionError();
        }
    }

    /** Useful HTTP request query parameters used by the application REST API. */
    public static final class QueryParams {

        /**
         * HTTP request query parameter denoting identifier namespace.
         *
         * <p>Used in connection with normalized name of an individual.
         */
        public static final String NAMESPACE = "namespace";

        /**
         * HTTP request query parameter denoting page number.
         *
         * <p>Used for paging in collections of results.
         *
         * @see #PAGE_SIZE
         */
        public static final String PAGE = "page";

        /**
         * HTTP request query parameter denoting page size.
         *
         * <p>Used for paging in collections of results.
         *
         * @see #PAGE
         */
        public static final String PAGE_SIZE = "size";

        private QueryParams() {
            throw new AssertionError();
        }
    }
}
