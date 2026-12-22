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
package cz.cvut.kbss.termit.persistence.dao.skos;

import cz.cvut.kbss.jopa.model.EntityManager;
import cz.cvut.kbss.termit.dto.TermInfo;
import cz.cvut.kbss.termit.environment.Environment;
import cz.cvut.kbss.termit.environment.Generator;
import cz.cvut.kbss.termit.exception.ShaclValidationException;
import cz.cvut.kbss.termit.exception.importing.UnsupportedImportMediaTypeException;
import cz.cvut.kbss.termit.exception.importing.VocabularyExistsException;
import cz.cvut.kbss.termit.model.User;
import cz.cvut.kbss.termit.model.acl.AccessControlList;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection;
import cz.cvut.kbss.termit.model.collection.TermCollection;
import cz.cvut.kbss.termit.model.resource.Document;
import cz.cvut.kbss.termit.persistence.context.DescriptorFactory;
import cz.cvut.kbss.termit.persistence.dao.BaseDaoTestRunner;
import cz.cvut.kbss.termit.persistence.dao.VocabularyDao;
import cz.cvut.kbss.termit.service.importer.VocabularyImporter;
import cz.cvut.kbss.termit.util.Constants;
import cz.cvut.kbss.termit.util.Vocabulary;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.ValueFactory;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.SKOS;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static cz.cvut.kbss.termit.environment.Environment.getPrimaryLabel;
import static cz.cvut.kbss.termit.environment.Generator.generateVocabulary;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SKOSImporterTest extends BaseDaoTestRunner {

    private static final String VOCABULARY_IRI_S = "http://onto.fel.cvut.cz/ontologies/application/termit";
    private static final URI VOCABULARY_IRI = URI.create(VOCABULARY_IRI_S);

    @Autowired
    private EntityManager em;

    @Autowired
    private DescriptorFactory descriptorFactory;

    @Autowired
    private VocabularyDao vocabularyDao;

    @Autowired
    private ApplicationContext context;

    private final Consumer<cz.cvut.kbss.termit.model.Vocabulary> persister =
            (cz.cvut.kbss.termit.model.Vocabulary v) -> vocabularyDao.persist(v);

    private final ValueFactory vf = SimpleValueFactory.getInstance();

    @BeforeEach
    void setUp() {
        final User author = Generator.generateUserWithId();
        Environment.setCurrentUser(author);
        transactional(() -> em.persist(author));
        transactional(() -> {
            final cz.cvut.kbss.termit.model.Vocabulary v = generateVocabulary();
            v.setUri(VOCABULARY_IRI);
            em.persist(v, descriptorFactory.vocabularyDescriptor(VOCABULARY_IRI));
        });
    }

    @AfterEach
    void tearDown() {
        transactional(() -> Environment.clearRepositoryAndCaches(em));
    }

    @Test
    void importVocabularyImportsItFromSpecifiedStream() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        transactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            try (final RepositoryConnection conn = repo.getConnection()) {
                assertTrue(conn.hasStatement(vf.createIRI(Vocabulary.s_c_user), RDF.TYPE, SKOS.CONCEPT, false));
                assertTrue(conn.hasStatement(vf.createIRI(Vocabulary.s_c_reader), RDF.TYPE, SKOS.CONCEPT, false));
                assertTrue(conn.hasStatement(vf.createIRI(Vocabulary.s_c_blocked_user), RDF.TYPE, SKOS.CONCEPT, false));
            }
        });
    }

    @Test
    void importVocabularyRenamesVocabularyIriWhenAlreadyPresent() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(true, null, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(true, null, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        transactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            try (final RepositoryConnection conn = repo.getConnection()) {
                assertTrue(conn.hasStatement(
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit-0"),
                        RDF.TYPE,
                        SKOS.CONCEPT_SCHEME,
                        false));
            }
        });
    }

    @Test
    void importVocabularyRenamesTermIriUponRenamingVocabularyIri() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(true, null, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(true, null, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        transactional(() -> {
            final List<cz.cvut.kbss.termit.model.Vocabulary> vocabularies = vocabularyDao.findAll();
            final Repository repo = em.unwrap(Repository.class);
            try (final RepositoryConnection conn = repo.getConnection()) {
                vocabularies.stream()
                        .filter(v -> !v.getUri().equals(VOCABULARY_IRI))
                        .forEach(v -> assertTrue(conn.hasStatement(
                                null, SKOS.IN_SCHEME, vf.createIRI(v.getUri().toString()), false)));
            }
        });
    }

    @Test
    void importThrowsIllegalArgumentExceptionWhenNoStreamIsProvided() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> sut.importVocabulary(
                            new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                            new VocabularyImporter.ImportInput(Constants.MediaType.TURTLE, (InputStream) null)));
        });
    }

    @Test
    void importThrowsIllegalArgumentExceptionWhenVocabularyIriIsGivenButDoesNotMatchTheImportedData() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> sut.importVocabulary(
                            new VocabularyImporter.ImportConfiguration(
                                    false, URI.create(VOCABULARY_IRI_S + "-1"), persister),
                            new VocabularyImporter.ImportInput(
                                    Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl"))));
        });
    }

    @Test
    void importInsertsImportedDataIntoContextBasedOnOntologyIdentifier() {
        final AtomicInteger existingStatementCountInDefault = new AtomicInteger(0);
        transactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            try (final RepositoryConnection conn = repo.getConnection()) {
                existingStatementCountInDefault.set(
                        conn.getStatements(null, null, null, false, (Resource) null).stream()
                                .toList()
                                .size());
            }
        });
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        transactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            try (final RepositoryConnection conn = repo.getConnection()) {
                final List<Resource> contexts = conn.getContextIDs().stream().toList();
                assertFalse(contexts.isEmpty());
                final Optional<Resource> ctx = contexts.stream()
                        .filter(r -> r.stringValue().contains(VOCABULARY_IRI.toString()))
                        .findFirst();
                assertTrue(ctx.isPresent());
                final List<Statement> inAll =
                        conn.getStatements(null, null, null, false).stream().toList();
                final List<Statement> inCtx = conn.getStatements(null, null, null, false, ctx.get()).stream()
                        .toList();
                assertEquals(inAll.size() - existingStatementCountInDefault.get(), inCtx.size());
            }
        });
    }

    @Test
    void importThrowsIllegalArgumentExceptionWhenTargetContextCannotBeDeterminedFromSpecifiedData() {
        final String input = """
                @prefix termit: <http://onto.fel.cvut.cz/ontologies/application/termit/> .
                @prefix rdf:   <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                @prefix owl:   <http://www.w3.org/2002/07/owl#> .
                @prefix xsd:   <http://www.w3.org/2001/XMLSchema#> .
                @prefix rdfs:  <http://www.w3.org/2000/01/rdf-schema#> .
                termit:blocked-user
                        a       <http://www.w3.org/2004/02/skos/core#Concept> ;
                        <http://www.w3.org/2004/02/skos/core#broader>
                                termit:user , <https://slovník.gov.cz/základní/pojem/typ-objektu> ;
                        <http://www.w3.org/2004/02/skos/core#inScheme>
                                <http://onto.fel.cvut.cz/ontologies/application/termit> ;
                        <http://www.w3.org/2004/02/skos/core#prefLabel>
                                "Blocked TermIt user"@en , "Zablokovaný uživatel TermItu"@cs .""";
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            final ShaclValidationException ex = assertThrows(
                    ShaclValidationException.class,
                    () -> sut.importVocabulary(
                            new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                            new VocabularyImporter.ImportInput(
                                    Constants.MediaType.TURTLE,
                                    new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)))));
            assertEquals(1, ex.getViolations().size());
            assertEquals(
                    URI.create(SKOS.CONCEPT_SCHEME.stringValue()),
                    ex.getViolations().getFirst().getTermUri());
        });
    }

    @Test
    void importThrowsUnsupportedImportMediaTypeExceptionForUnsupportedDataType() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            assertThrows(
                    UnsupportedImportMediaTypeException.class,
                    () -> sut.importVocabulary(
                            new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                            new VocabularyImporter.ImportInput(
                                    Constants.MediaType.EXCEL, Environment.loadFile("data/test-glossary.ttl"))));
        });
    }

    @Test
    void importReturnsVocabularyInstanceConstructedFromImportedData() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            final cz.cvut.kbss.termit.model.Vocabulary result = sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
            assertNotNull(result);
            assertEquals(VOCABULARY_IRI, result.getUri());
            assertEquals("Vocabulary of system TermIt - glossary", getPrimaryLabel(result));
        });
    }

    @Test
    void importGeneratesRelationshipsBetweenTermsAndVocabulary() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        transactional(() -> {
            try (final RepositoryConnection conn = em.unwrap(Repository.class).getConnection()) {
                final List<Resource> terms = conn.getStatements(null, RDF.TYPE, SKOS.CONCEPT).stream()
                        .map(Statement::getSubject)
                        .toList();
                assertFalse(terms.isEmpty());
                terms.forEach(t -> {
                    final List<Statement> inScheme =
                            conn.getStatements(t, SKOS.IN_SCHEME, vf.createIRI(VOCABULARY_IRI_S)).stream()
                                    .toList();
                    assertFalse(inScheme.isEmpty());
                });
            }
        });
    }

    @Test
    void importGeneratesTopConceptAssertions() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        transactional(() -> {
            try (final RepositoryConnection conn = em.unwrap(Repository.class).getConnection()) {
                final List<Value> terms = conn.getStatements(null, SKOS.HAS_TOP_CONCEPT, null).stream()
                        .map(Statement::getObject)
                        .collect(Collectors.toList());
                assertEquals(1, terms.size());
                assertThat(terms, hasItem(vf.createIRI(Vocabulary.s_c_user)));
            }
        });
    }

    @Test
    void importGeneratesTopConceptAssertionsForGlossaryUsingNarrowerProperty() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary-narrower.ttl")));
        });
        transactional(() -> {
            try (final RepositoryConnection conn = em.unwrap(Repository.class).getConnection()) {
                final List<Value> terms = conn.getStatements(null, SKOS.HAS_TOP_CONCEPT, null).stream()
                        .map(Statement::getObject)
                        .collect(Collectors.toList());
                assertEquals(1, terms.size());
                assertThat(terms, hasItem(vf.createIRI(Vocabulary.s_c_user)));
            }
        });
    }

    @Test
    void importFailsIfAnEmptyLanguageTagIsProvidedForMultilingualProperties() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            final ShaclValidationException ex = assertThrows(
                    ShaclValidationException.class,
                    () -> sut.importVocabulary(
                            new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                            new VocabularyImporter.ImportInput(
                                    Constants.MediaType.TURTLE,
                                    Environment.loadFile("data/test-glossary.ttl"),
                                    Environment.loadFile(
                                            "data/test-glossary-with-definition-with-empty-language-tag.ttl"))));
            assertEquals(1, ex.getViolations().size());
            assertEquals(
                    URI.create("http://www.w3.org/ns/shacl#DatatypeConstraintComponent"),
                    ex.getViolations().getFirst().getSourceConstraintComponent());
        });
    }

    @Test
    void importThrowsVocabularyExistsExceptionWhenVocabularyExists() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            assertThrows(
                    VocabularyExistsException.class,
                    () -> sut.importVocabulary(
                            new VocabularyImporter.ImportConfiguration(false, null, persister),
                            new VocabularyImporter.ImportInput(
                                    Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl"))));
        });
    }

    @Test
    void importConnectsExistingDocumentToReimportedVocabulary() {
        final Document document = Generator.generateDocumentWithId();
        transactional(() -> {
            final cz.cvut.kbss.termit.model.Vocabulary existing = findVocabulary();
            existing.setDocument(document);
            em.persist(document, descriptorFactory.documentDescriptor(VOCABULARY_IRI));
        });

        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        final cz.cvut.kbss.termit.model.Vocabulary result = findVocabulary();
        assertNotNull(result);
        assertNotNull(result.getDocument());
        assertEquals(document, result.getDocument());
    }

    private cz.cvut.kbss.termit.model.Vocabulary findVocabulary() {
        return em.find(
                cz.cvut.kbss.termit.model.Vocabulary.class,
                SKOSImporterTest.VOCABULARY_IRI,
                descriptorFactory.vocabularyDescriptor(SKOSImporterTest.VOCABULARY_IRI));
    }

    @Test
    void importSkipsAssertedTopConceptOfStatements() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE,
                            Environment.loadFile("data/test-glossary-with-topconceptof.ttl")));
        });
        transactional(() -> {
            try (final RepositoryConnection conn = em.unwrap(Repository.class).getConnection()) {
                final List<Value> terms = conn.getStatements(null, SKOS.HAS_TOP_CONCEPT, null).stream()
                        .map(Statement::getObject)
                        .collect(Collectors.toList());
                assertEquals(1, terms.size());
                assertThat(terms, hasItem(vf.createIRI(Vocabulary.s_c_user)));
                assertFalse(conn.hasStatement(vf.createIRI(Vocabulary.s_c_user), SKOS.TOP_CONCEPT_OF, null, false));
            }
        });
    }

    @Test
    void importResolvesVocabularyDescription() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });

        final Optional<cz.cvut.kbss.termit.model.Vocabulary> result = vocabularyDao.find(VOCABULARY_IRI);
        assertTrue(result.isPresent());
        assertThat(result.get().getDescription().get(Environment.LANGUAGE), not(emptyOrNullString()));
    }

    @Test
    void importConnectsExistingAccessControlListToImportedVocabulary() {
        transactional(() -> {
            final cz.cvut.kbss.termit.model.Vocabulary existing = findVocabulary();
            final AccessControlList acl = Generator.generateAccessControlList(false);
            existing.setAcl(acl.getUri());
            em.persist(acl, descriptorFactory.accessControlListDescriptor());
        });
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });

        final cz.cvut.kbss.termit.model.Vocabulary result = findVocabulary();
        assertNotNull(result);
        assertNotNull(result.getAcl());
    }

    @Test
    void importImportsVocabularyLabelAndDescriptionInAllDeclaredLanguages() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });
        final Set<String> languages = Set.of("en", "cs");

        final Optional<cz.cvut.kbss.termit.model.Vocabulary> result = vocabularyDao.find(VOCABULARY_IRI);
        assertTrue(result.isPresent());
        languages.forEach(lang -> {
            assertThat(result.get().getLabel().get(lang), not(emptyOrNullString()));
            assertThat(result.get().getDescription().get(lang), not(emptyOrNullString()));
        });
    }

    @ParameterizedTest
    @CsvSource({Constants.MediaType.TURTLE, Constants.MediaType.RDF_XML, "application/n-triples"})
    void supportsMediaTypeReturnsTrueForSupportedRDFBasedMediaTypes(String mediaType) {
        assertTrue(SKOSImporter.supportsMediaType(mediaType));
    }

    @Test
    void supportsMediaTypeReturnsFalseForUnsupportedMediaType() {
        assertFalse(SKOSImporter.supportsMediaType(Constants.MediaType.EXCEL));
    }

    @Test
    void importVocabularyRemovesSelfReferencingSkosStatements() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE,
                            Environment.loadFile("data/test-glossary-self-referencing-terms.ttl")));
        });

        transactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            try (final RepositoryConnection conn = repo.getConnection()) {
                final IRI term = conn.getValueFactory().createIRI(Vocabulary.s_c_user);
                assertTrue(conn.hasStatement(term, RDF.TYPE, SKOS.CONCEPT, false));
                assertFalse(conn.hasStatement(term, SKOS.RELATED, term, false));
                assertFalse(conn.hasStatement(term, SKOS.RELATED_MATCH, term, false));
                assertFalse(conn.hasStatement(term, SKOS.EXACT_MATCH, term, false));
            }
        });
    }

    @Test
    void importVocabularyUsesPreferredNamespaceFromImportedData() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });

        final cz.cvut.kbss.termit.model.Vocabulary result = findVocabulary();
        assertNotNull(result);
        assertEquals("http://onto.fel.cvut.cz/ontologies/application/termit/", result.getPreferredNamespaceUri());
    }

    @Test
    void importVocabularyUsesSpecifiedPrimaryLanguage() {
        final String lang = "pl";
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary-with-language.ttl")));
        });

        final cz.cvut.kbss.termit.model.Vocabulary result = findVocabulary();
        assertNotNull(result);
        assertEquals(lang, result.getPrimaryLanguage());
    }

    @Test
    void importVocabularyUsesLabelLanguageWhenNoPrimaryLanguageIsImported() {
        final String lang = "pl";
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE,
                            Environment.loadFile("data/test-glossary-without-language.ttl")));
        });

        final cz.cvut.kbss.termit.model.Vocabulary result = findVocabulary();
        assertNotNull(result);
        assertEquals(lang, result.getPrimaryLanguage());
        assertEquals("Słownictwo systemu TermIt - glosariusz", result.getPrimaryLabel());
        assertEquals(
                "To jest wersja testowa słownictwa TermIt",
                result.getDescription().get(lang));
    }

    @Test
    void importVocabularyUsesLabelLanguageMatchingInstanceWhenNoPrimaryLanguageIsImported() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE,
                            Environment.loadFile(
                                    "data/test-glossary-without-language-and-label-matching-instance.ttl")));
        });

        final cz.cvut.kbss.termit.model.Vocabulary result = findVocabulary();
        assertNotNull(result);
        assertEquals(Environment.LANGUAGE, result.getPrimaryLanguage());
        assertEquals("Vocabulary of system TermIt - glossary", result.getPrimaryLabel());
        // description was imported even when it does not match the language
        assertEquals(
                "To jest wersja testowa słownictwa TermIt",
                result.getDescription().get("pl"));
    }

    @Test
    void importFailsIfTermDoesNotHaveAnyLabel() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            final ShaclValidationException ex = assertThrows(
                    ShaclValidationException.class,
                    () -> sut.importVocabulary(
                            new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                            new VocabularyImporter.ImportInput(
                                    Constants.MediaType.TURTLE,
                                    Environment.loadFile("data/test-glossary-term-without-label.ttl"))));
            assertEquals(1, ex.getViolations().size());
            final var violation = ex.getViolations().getFirst();
            assertEquals(
                    URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/blocked-user"),
                    violation.getTermUri());
            assertEquals(URI.create(SKOS.PREF_LABEL.stringValue()), violation.getResultPath());
            assertEquals(
                    URI.create("http://www.w3.org/ns/shacl#MinCountConstraintComponent"),
                    violation.getSourceConstraintComponent());
            assertEquals(Set.of("cs", "de", "en"), violation.getMessage().getLanguages());
        });
    }

    @Test
    void importResolvesVocabularyNamespaceFromTermIrisWhenItIsNotExplicitlySpecified() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary-no-separator.ttl")));
        });

        final Optional<cz.cvut.kbss.termit.model.Vocabulary> result = vocabularyDao.find(VOCABULARY_IRI);
        assertTrue(result.isPresent());
        final List<TermInfo> terms = em.createQuery(
                        "SELECT t FROM TermInfo t WHERE t.vocabulary = :vocabulary", TermInfo.class)
                .setParameter("vocabulary", VOCABULARY_IRI)
                .getResultList();
        terms.forEach(t -> {
            assertThat(t.getUri().toString(), startsWith(VOCABULARY_IRI_S));
            assertThat(t.getUri().toString(), not(containsString("/pojem")));
        });
    }

    private static URI iri(String localName) {
        return URI.create(VOCABULARY_IRI_S + "/" + localName);
    }

    @Test
    void importRemovesExistingUnorderedCollectionsBeforeReplacingExistingVocabulary() {
        final cz.cvut.kbss.termit.model.Vocabulary v = findVocabulary();
        final TermCollection unordered = Generator.generateTermCollection(v);
        transactional(() -> em.persist(unordered, descriptorFactory.vocabularyDescriptor(v)));

        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE, Environment.loadFile("data/test-glossary.ttl")));
        });

        final TermCollection removed = readOnlyTransactional(() -> em.find(TermCollection.class, unordered.getUri()));
        assertNull(removed, "Existing collection was not removed!");
    }

    @Test
    void importImportsValidUnorderedSkosCollection() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE,
                            Environment.loadFile("data/test-glossary-with-collections.ttl")));
        });

        final TermCollection imported =
                readOnlyTransactional(() -> em.find(TermCollection.class, iri("unordered-collection")));
        assertNotNull(imported);
        assertEquals(2, imported.getMembers().size());
        assertEquals(Set.of(iri("user"), iri("blocked-user")), imported.getMembers());
        assertEquals("Unordered collection", imported.getLabel().get("en"));
        assertTrue(imported.getTypes().isEmpty());
    }

    @Test
    void importImportsValidOrderedSkosCollection() {
        transactional(() -> {
            final SKOSImporter sut = context.getBean(SKOSImporter.class);
            sut.importVocabulary(
                    new VocabularyImporter.ImportConfiguration(false, VOCABULARY_IRI, persister),
                    new VocabularyImporter.ImportInput(
                            Constants.MediaType.TURTLE,
                            Environment.loadFile("data/test-glossary-with-collections.ttl")));
        });

        final OrderedTermCollection imported =
                readOnlyTransactional(() -> em.find(OrderedTermCollection.class, iri("ordered-collection")));
        assertNotNull(imported);
        assertEquals(3, imported.getMembers().size());
        assertEquals(List.of(iri("reader"), iri("user"), iri("unordered-collection")), imported.getMembers());
        assertEquals("Ordered collection", imported.getLabel().get("en"));
    }
}
