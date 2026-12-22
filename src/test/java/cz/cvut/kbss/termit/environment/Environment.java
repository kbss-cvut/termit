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
package cz.cvut.kbss.termit.environment;

import cz.cvut.kbss.jopa.model.EntityManager;
import cz.cvut.kbss.jsonld.JsonLd;
import cz.cvut.kbss.termit.config.WebAppConfig;
import cz.cvut.kbss.termit.dto.listing.FlatTermDto;
import cz.cvut.kbss.termit.dto.listing.TermDto;
import cz.cvut.kbss.termit.dto.mapper.DtoMapper;
import cz.cvut.kbss.termit.dto.mapper.DtoMapperImpl;
import cz.cvut.kbss.termit.model.Term;
import cz.cvut.kbss.termit.model.User;
import cz.cvut.kbss.termit.model.UserAccount;
import cz.cvut.kbss.termit.security.model.AuthenticationToken;
import cz.cvut.kbss.termit.security.model.TermItUserDetails;
import cz.cvut.kbss.termit.util.Configuration;
import cz.cvut.kbss.termit.util.Constants;
import cz.cvut.kbss.termit.util.Vocabulary;
import org.eclipse.rdf4j.model.ValueFactory;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.springframework.http.MediaType;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

public class Environment {

    public static final String BASE_URI = Vocabulary.ONTOLOGY_IRI_TERMIT;

    public static final String LANGUAGE = Constants.DEFAULT_LANGUAGE;

    private static JsonMapper objectMapper;

    private static JsonMapper jsonLdObjectMapper;

    private static final DtoMapper DTO_MAPPER = initDtoMapper();

    private static DtoMapper initDtoMapper() {
        final DtoMapperImpl dtoMapper = new DtoMapperImpl();
        final Configuration config = new Configuration();
        config.getPersistence().setLanguage(LANGUAGE);
        dtoMapper.setConfig(config);
        return dtoMapper;
    }

    /**
     * Initializes security context with the specified user.
     *
     * @param user User to set as currently authenticated
     */
    public static Authentication setCurrentUser(UserAccount user) {
        final TermItUserDetails userDetails = new TermItUserDetails(user, new HashSet<>());
        SecurityContext context = new SecurityContextImpl();
        Authentication authentication = new AuthenticationToken(userDetails.getAuthorities(), userDetails);
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        return authentication;
    }

    /** @see #setCurrentUser(UserAccount) */
    public static void setCurrentUser(User user) {
        final UserAccount ua = new UserAccount();
        ua.setUri(user.getUri());
        ua.setFirstName(user.getFirstName());
        ua.setLastName(user.getLastName());
        ua.setUsername(user.getUsername());
        ua.setTypes(user.getTypes());
        setCurrentUser(ua);
    }

    public static UserAccount getCurrentUser() {
        final SecurityContext context = SecurityContextHolder.getContext();
        if (context.getAuthentication() == null) {
            return null;
        }

        final TermItUserDetails userDetails =
                (TermItUserDetails) context.getAuthentication().getDetails();
        assert userDetails != null;
        return userDetails.getUser();
    }

    /** Resets security context, removing any previously set data. */
    public static void resetCurrentUser() {
        SecurityContextHolder.clearContext();
    }

    /**
     * Gets a Jackson {@link JsonMapper} for mapping JSON to Java and vice versa.
     *
     * @return {@code ObjectMapper}
     */
    public static JsonMapper getObjectMapper() {
        if (objectMapper == null) {
            objectMapper = WebAppConfig.createJsonObjectMapper();
        }
        return objectMapper;
    }

    /**
     * Gets a Jackson {@link JsonMapper} for mapping JSON-LD to Java and vice versa.
     *
     * @return {@code ObjectMapper}
     */
    public static JsonMapper getJsonLdObjectMapper() {
        if (jsonLdObjectMapper == null) {
            jsonLdObjectMapper = WebAppConfig.createJsonLdObjectMapper();
        }
        return jsonLdObjectMapper;
    }

    public static DtoMapper getDtoMapper() {
        return DTO_MAPPER;
    }

    /**
     * Creates a Jackson JSON-LD message converter.
     *
     * @return JSON-LD message converter
     */
    public static HttpMessageConverter<?> createJsonLdMessageConverter() {
        final JacksonJsonHttpMessageConverter converter = new JacksonJsonHttpMessageConverter(getJsonLdObjectMapper());
        converter.setSupportedMediaTypes(Collections.singletonList(MediaType.valueOf(JsonLd.MEDIA_TYPE)));
        return converter;
    }

    public static HttpMessageConverter<?> createDefaultMessageConverter() {
        return new JacksonJsonHttpMessageConverter(getObjectMapper());
    }

    public static HttpMessageConverter<?> createStringEncodingMessageConverter() {
        return new StringHttpMessageConverter(StandardCharsets.UTF_8);
    }

    public static HttpMessageConverter<?> createResourceMessageConverter() {
        return new ResourceHttpMessageConverter();
    }

    public static HttpMessageConverter<?> createByteArrayMessageConverter() {
        return new ByteArrayHttpMessageConverter();
    }

    public static InputStream loadFile(String file) {
        return Environment.class.getClassLoader().getResourceAsStream(file);
    }

    /**
     * Loads TermIt ontological model into the underlying repository, so that RDFS inference (mainly class and property
     * hierarchy) can be exploited.
     *
     * <p>Note that the specified {@code em} has to be transactional, so that a connection to the underlying repository
     * is open.
     *
     * @param em Transactional {@code EntityManager} used to unwrap the underlying repository
     */
    public static void addModelStructureForRdfsInference(EntityManager em) {
        final Repository repo = em.unwrap(Repository.class);
        try (final RepositoryConnection conn = repo.getConnection()) {
            conn.begin();
            try (final DirectoryStream<Path> files = Files.newDirectoryStream(OntologyDownloader.getDirectory())) {
                for (Path f : files) {
                    conn.add(f.toFile(), BASE_URI, RDFFormat.TURTLE);
                }
            }
            conn.add(new File("ontology/termit.ttl"), BASE_URI, RDFFormat.TURTLE);
            conn.add(
                    Environment.class.getClassLoader().getResourceAsStream("ontologies/skos.rdf"),
                    "",
                    RDFFormat.RDFXML);
            conn.commit();
        } catch (IOException e) {
            throw new RuntimeException("Unable to load TermIt model for import.", e);
        }
    }

    /**
     * Clears the underlying repository and JOPA second-level cache.
     *
     * @param em EntityManager to allow access to the underlying repository
     */
    public static void clearRepositoryAndCaches(EntityManager em) {
        final Repository repo = em.unwrap(Repository.class);
        try (final RepositoryConnection conn = repo.getConnection()) {
            conn.begin();
            conn.clear();
            conn.commit();
        }
        em.getEntityManagerFactory().getCache().evictAll();
    }

    public static List<TermDto> termsToDtos(List<Term> terms) {
        return terms.stream().map(TermDto::new).collect(Collectors.toList());
    }

    public static List<FlatTermDto> termsToFlatDtos(List<Term> terms) {
        return terms.stream().map(FlatTermDto::new).collect(Collectors.toList());
    }

    /**
     * Adds relation into entity manager connection
     *
     * @implNote call in transactional
     */
    public static void addRelation(URI subject, URI predicate, URI object, EntityManager em) {
        final Repository repo = em.unwrap(Repository.class);
        try (RepositoryConnection conn = repo.getConnection()) {
            final ValueFactory vf = conn.getValueFactory();
            conn.begin();
            conn.add(
                    vf.createIRI(subject.toString()),
                    vf.createIRI(predicate.toString()),
                    vf.createIRI(object.toString()));
            conn.commit();
        }
    }

    /** @return label in {@link #LANGUAGE} */
    public static String getPrimaryLabel(Term term) {
        return term.getLabel(Environment.LANGUAGE);
    }

    /** @return label in {@link #LANGUAGE} */
    public static String getPrimaryLabel(cz.cvut.kbss.termit.model.Vocabulary vocabulary) {
        return vocabulary.getLabel(Environment.LANGUAGE);
    }

    /**
     * Sets label in {@link #LANGUAGE}
     *
     * @param label label to set
     */
    public static void setPrimaryLabel(Term term, String label) {
        term.setLabel(Environment.LANGUAGE, label);
    }

    /**
     * Sets label in {@link #LANGUAGE} And sets primary language to {@link #LANGUAGE} as well.
     *
     * @param label label to set
     */
    public static void setPrimaryLabel(cz.cvut.kbss.termit.model.Vocabulary vocabulary, String label) {
        vocabulary.setLabel(Environment.LANGUAGE, label);
        vocabulary.setPrimaryLanguage(Environment.LANGUAGE);
    }
}
