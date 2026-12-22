package cz.cvut.kbss.termit.persistence.dao.meta;

import cz.cvut.kbss.jopa.model.EntityManager;
import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.jopa.vocabulary.SKOS;
import cz.cvut.kbss.termit.dto.meta.AnnotatedTermRelationship;
import cz.cvut.kbss.termit.dto.meta.TermRelationshipAnnotation;
import cz.cvut.kbss.termit.dto.rdf.RdfRelationship;
import cz.cvut.kbss.termit.environment.Environment;
import cz.cvut.kbss.termit.event.BeforeTermRemovedEvent;
import cz.cvut.kbss.termit.model.Term;
import cz.cvut.kbss.termit.persistence.dao.BaseDaoTestRunner;
import cz.cvut.kbss.termit.service.repository.removal.SubTermRemovalStrategy;
import cz.cvut.kbss.termit.service.repository.removal.TermRemovalParams;
import org.eclipse.rdf4j.model.ValueFactory;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TermRelationshipAnnotationDaoTest extends BaseDaoTestRunner {

    private static final URI SUBJECT = URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/subject");
    private static final URI OBJECT = URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/object");
    private static final URI ANNOTATION_PROPERTY =
            URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/approved");

    @Autowired
    private EntityManager em;

    @Autowired
    private TermRelationshipAnnotationDao sut;

    @AfterEach
    void tearDown() {
        transactional(() -> Environment.clearRepositoryAndCaches(em));
    }

    @Test
    void findAllForSubjectRetrievesAnnotationsForGivenTerm() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/approved> "true"^^<http://www.w3.org/2001/XMLSchema#boolean> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/approved> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));

        final Term term = em.find(Term.class, SUBJECT);
        final List<TermRelationshipAnnotation> result = sut.findAllForSubject(term);
        assertThat(
                result,
                hasItem(new TermRelationshipAnnotation(
                        new RdfRelationship(SUBJECT, URI.create(SKOS.BROADER), OBJECT), ANNOTATION_PROPERTY, true)));
    }

    @Test
    void findAllForSubjectExcludesOtherSubjectsWhenMultipleAnnotationPropertiesExist() {
        final String data = """
                @prefix t: <http://onto.fel.cvut.cz/ontologies/application/termit/> .
                @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .

                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit> a skos:ConceptScheme .
                    t:subject a skos:Concept ;
                        skos:prefLabel "Subject"@en ;
                        skos:inScheme <http://onto.fel.cvut.cz/ontologies/application/termit> ;
                        skos:broader t:object .
                    t:other a skos:Concept ; skos:broader t:object .
                    t:object a skos:Concept .
                    << t:subject skos:broader t:object >> t:approved true .
                    << t:other skos:broader t:object >> t:approved false ; t:reviewed true .
                }
                t:custom-attributes {
                    t:approved a t:custom-attribute ; rdfs:label "Approved"@en ; rdfs:domain rdf:Statement .
                    t:reviewed a t:custom-attribute ; rdfs:label "Reviewed"@en ; rdfs:domain rdf:Statement .
                }
                """;
        transactional(() -> loadData(data));

        final Term term = em.find(Term.class, SUBJECT);
        final List<TermRelationshipAnnotation> result = sut.findAllForSubject(term);

        assertEquals(
                List.of(new TermRelationshipAnnotation(
                        new RdfRelationship(SUBJECT, URI.create(SKOS.BROADER), OBJECT), ANNOTATION_PROPERTY, true)),
                result);
    }

    @Test
    void findAllForSubjectReturnsEmptyWhenNoAnnotationPropertiesAreConfigured() {
        final String data = """
                @prefix t: <http://onto.fel.cvut.cz/ontologies/application/termit/> .
                @prefix skos: <http://www.w3.org/2004/02/skos/core#> .

                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit> a skos:ConceptScheme .
                    t:subject a skos:Concept ;
                        skos:prefLabel "Subject"@en ;
                        skos:inScheme <http://onto.fel.cvut.cz/ontologies/application/termit> ;
                        skos:broader t:object .
                    t:object a skos:Concept .
                    << t:subject skos:broader t:object >> t:approved true .
                }
                """;
        transactional(() -> loadData(data));

        assertTrue(sut.findAllForSubject(em.find(Term.class, SUBJECT)).isEmpty());
    }

    private void loadData(String data) {
        final Repository repo = em.unwrap(Repository.class);
        try (final RepositoryConnection conn = repo.getConnection()) {
            conn.add(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)), null, RDFFormat.TRIGSTAR);
        } catch (IOException e) {
            throw new RuntimeException("Unable to load test data.", e);
        }
    }

    @Test
    void findAllForSubjectRetrievesAnnotationsOfSymmetricRelationshipsWhereGivenTermIsObject() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/approved> "true"^^<http://www.w3.org/2001/XMLSchema#boolean> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/approved> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));

        final Term term = em.find(Term.class, OBJECT);
        final List<TermRelationshipAnnotation> result = sut.findAllForSubject(term);
        assertThat(
                result,
                hasItem(new TermRelationshipAnnotation(
                        new RdfRelationship(OBJECT, URI.create(SKOS.RELATED), SUBJECT), ANNOTATION_PROPERTY, true)));
    }

    @Test
    void updateTermRelationshipAnnotationSavesNewValuesOfSpecifiedRelationshipAnnotation() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/approved> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));
        final TermRelationshipAnnotation annotation = new TermRelationshipAnnotation(
                new RdfRelationship(SUBJECT, URI.create(SKOS.RELATED), OBJECT), ANNOTATION_PROPERTY, true);

        transactional(() -> sut.updateTermRelationshipAnnotation(annotation));

        readOnlyTransactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            final ValueFactory vf = repo.getValueFactory();
            try (final RepositoryConnection conn = repo.getConnection()) {
                assertTrue(conn.hasStatement(
                        vf.createTriple(
                                vf.createIRI(SUBJECT.toString()),
                                vf.createIRI(SKOS.RELATED),
                                vf.createIRI(OBJECT.toString())),
                        vf.createIRI(ANNOTATION_PROPERTY.toString()),
                        vf.createLiteral(true),
                        false,
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit")));
            }
        });
    }

    @Test
    void updateTermRelationshipAnnotationReplacesExistingValues() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/approved> "true"^^<http://www.w3.org/2001/XMLSchema#boolean> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/approved> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));

        final TermRelationshipAnnotation annotation = new TermRelationshipAnnotation(
                new RdfRelationship(SUBJECT, URI.create(SKOS.RELATED), OBJECT), ANNOTATION_PROPERTY, false);
        transactional(() -> sut.updateTermRelationshipAnnotation(annotation));

        readOnlyTransactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            final ValueFactory vf = repo.getValueFactory();
            try (final RepositoryConnection conn = repo.getConnection()) {
                assertFalse(conn.hasStatement(
                        vf.createTriple(
                                vf.createIRI(SUBJECT.toString()),
                                vf.createIRI(SKOS.RELATED),
                                vf.createIRI(OBJECT.toString())),
                        vf.createIRI(ANNOTATION_PROPERTY.toString()),
                        vf.createLiteral(true),
                        false,
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit")));
                assertTrue(conn.hasStatement(
                        vf.createTriple(
                                vf.createIRI(SUBJECT.toString()),
                                vf.createIRI(SKOS.RELATED),
                                vf.createIRI(OBJECT.toString())),
                        vf.createIRI(ANNOTATION_PROPERTY.toString()),
                        vf.createLiteral(false),
                        false,
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit")));
            }
        });
    }

    @Test
    void updateTermRelationshipAnnotationSupportsResolvingContextWhenSubjectTermIsActuallyObjectOfAssertedStatement() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en ;
                    <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/subject> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/subject> >> <http://onto.fel.cvut.cz/ontologies/application/termit/approved> "true"^^<http://www.w3.org/2001/XMLSchema#boolean> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/approved> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));

        final TermRelationshipAnnotation annotation = new TermRelationshipAnnotation(
                new RdfRelationship(SUBJECT, URI.create(SKOS.RELATED), OBJECT), ANNOTATION_PROPERTY, false);
        transactional(() -> sut.updateTermRelationshipAnnotation(annotation));

        readOnlyTransactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            final ValueFactory vf = repo.getValueFactory();
            try (final RepositoryConnection conn = repo.getConnection()) {
                assertFalse(conn.hasStatement(
                        vf.createTriple(
                                vf.createIRI(OBJECT.toString()),
                                vf.createIRI(SKOS.RELATED),
                                vf.createIRI(SUBJECT.toString())),
                        vf.createIRI(ANNOTATION_PROPERTY.toString()),
                        vf.createLiteral(true),
                        false,
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit")));
                assertTrue(conn.hasStatement(
                        vf.createTriple(
                                vf.createIRI(OBJECT.toString()),
                                vf.createIRI(SKOS.RELATED),
                                vf.createIRI(SUBJECT.toString())),
                        vf.createIRI(ANNOTATION_PROPERTY.toString()),
                        vf.createLiteral(false),
                        false,
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit")));
            }
        });
    }

    @Test
    void getRelationshipsAnnotatedByTermRetrievesRelationshipsAnnotatedByGivenTerm() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/annotated-by> <http://onto.fel.cvut.cz/ontologies/application/termit/annotating-term> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/annotated-by> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Annotated by"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));

        final Term annotatingTerm =
                new Term(URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/annotating-term"));
        final List<AnnotatedTermRelationship> result = sut.getRelationshipsAnnotatedByTerm(annotatingTerm);
        assertEquals(1, result.size());
        assertEquals(SUBJECT, result.getFirst().getSubject().getUri());
        assertEquals(OBJECT, result.getFirst().getObject().getUri());
        assertEquals(URI.create(SKOS.BROADER), result.getFirst().getProperty());
        assertEquals(
                URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/annotated-by"),
                result.getFirst().getAnnotationProperty());
    }

    @Test
    void updateTermRelationshipAnnotationReplacesExistingValuesWithoutRemovingOtherAnnotations() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/approved> "true"^^<http://www.w3.org/2001/XMLSchema#boolean> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://www.w3.org/2000/01/rdf-schema#comment> "Comment" .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/approved> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));

        final TermRelationshipAnnotation annotation = new TermRelationshipAnnotation(
                new RdfRelationship(SUBJECT, URI.create(SKOS.RELATED), OBJECT), ANNOTATION_PROPERTY, false);
        transactional(() -> sut.updateTermRelationshipAnnotation(annotation));

        readOnlyTransactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            final ValueFactory vf = repo.getValueFactory();
            try (final RepositoryConnection conn = repo.getConnection()) {
                assertTrue(conn.hasStatement(
                        vf.createTriple(
                                vf.createIRI(SUBJECT.toString()),
                                vf.createIRI(SKOS.RELATED),
                                vf.createIRI(OBJECT.toString())),
                        vf.createIRI(ANNOTATION_PROPERTY.toString()),
                        vf.createLiteral(false),
                        false,
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit")));
                assertTrue(conn.hasStatement(
                        vf.createTriple(
                                vf.createIRI(SUBJECT.toString()),
                                vf.createIRI(SKOS.RELATED),
                                vf.createIRI(OBJECT.toString())),
                        RDFS.COMMENT,
                        null,
                        false,
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit")));
            }
        });
    }

    @Test
    void findAllForSubjectRetrievesMultilingualAnnotationsForGivenTerm() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/multilingual-annotation> "Česky"@cs .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/multilingual-annotation> "English"@en .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/multilingual-annotation> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Multilingual annotation"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));

        final Term term = em.find(Term.class, SUBJECT);
        final List<TermRelationshipAnnotation> result = sut.findAllForSubject(term);
        assertThat(
                result,
                hasItem(new TermRelationshipAnnotation(
                        new RdfRelationship(SUBJECT, URI.create(SKOS.BROADER), OBJECT),
                        URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/multilingual-annotation"),
                        new MultilingualString(Map.of("cs", "Česky", "en", "English")))));
    }

    @Test
    void updateTermRelationshipAnnotationSavesMultilingualStringValues() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#related> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/multilingual-annotation> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));
        final URI annotationProperty =
                URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/multilingual-annotation");
        final MultilingualString value = new MultilingualString(Map.of("cs", "Hodnota", "en", "Value"));
        final TermRelationshipAnnotation annotation = new TermRelationshipAnnotation(
                new RdfRelationship(SUBJECT, URI.create(SKOS.RELATED), OBJECT), annotationProperty, value);

        transactional(() -> sut.updateTermRelationshipAnnotation(annotation));

        readOnlyTransactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            final ValueFactory vf = repo.getValueFactory();
            try (final RepositoryConnection conn = repo.getConnection()) {
                value.forEach((lang, label) -> assertTrue(conn.hasStatement(
                        vf.createTriple(
                                vf.createIRI(SUBJECT.toString()),
                                vf.createIRI(SKOS.RELATED),
                                vf.createIRI(OBJECT.toString())),
                        vf.createIRI(annotationProperty.toString()),
                        vf.createLiteral(label, lang),
                        false,
                        vf.createIRI("http://onto.fel.cvut.cz/ontologies/application/termit"))));
            }
        });
    }

    @Test
    void findAllForSubjectReturnsAnnotationsOfInverseSideOfSymmetricCustomAttribute() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en ;
                    <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://onto.fel.cvut.cz/ontologies/application/termit/symmetric-custom-attribute> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://onto.fel.cvut.cz/ontologies/application/termit/symmetric-custom-attribute> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/approved> "true"^^<http://www.w3.org/2001/XMLSchema#boolean> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/approved> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                    <http://onto.fel.cvut.cz/ontologies/application/termit/symmetric-custom-attribute> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute>, <http://www.w3.org/2002/07/owl#SymmetricProperty> ;
                        rdfs:label "Symmetric custom attribute"@en ;
                        rdfs:domain <http://www.w3.org/2004/02/skos/core#Concept> ;
                        rdfs:range <http://www.w3.org/2004/02/skos/core#Concept> .
                }
                # This simulates inferred inverse side
                <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://onto.fel.cvut.cz/ontologies/application/termit/symmetric-custom-attribute> <http://onto.fel.cvut.cz/ontologies/application/termit/subject> .
                """;
        transactional(() -> loadData(data));

        final Term t = new Term(OBJECT);
        t.setVocabulary(URI.create("http://onto.fel.cvut.cz/ontologies/application/termit"));
        final List<TermRelationshipAnnotation> result = sut.findAllForSubject(t);
        assertEquals(1, result.size());
        final TermRelationshipAnnotation annotation = result.getFirst();
        assertEquals(
                new RdfRelationship(
                        OBJECT,
                        URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/symmetric-custom-attribute"),
                        SUBJECT),
                annotation.getRelationship());
        assertEquals(ANNOTATION_PROPERTY, annotation.getAttribute());
        assertEquals(Set.of(true), annotation.getValue());
    }

    @Test
    void onTermRemovedRemovesAnnotationsOfStatementsWhereRemovedTermIsSubject() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/approved> "true"^^<http://www.w3.org/2001/XMLSchema#boolean> .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/approved> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));
        final String validationQuery =
                "ASK WHERE { << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> ?ap ?av . }";
        assertTrue(em.createNativeQuery(validationQuery, Boolean.class).getSingleResult());

        final Term removed = new Term(SUBJECT);
        removed.setVocabulary(URI.create("http://onto.fel.cvut.cz/ontologies/application/termit"));
        final BeforeTermRemovedEvent evt = new BeforeTermRemovedEvent(
                this, new TermRemovalParams(removed, SubTermRemovalStrategy.CASCADE, true, true));
        transactional(() -> sut.onTermRemoved(evt));
        assertFalse(em.createNativeQuery(validationQuery, Boolean.class).getSingleResult());
    }

    @Test
    void onTermRemovedRemovesAnnotationsWhereTermIsAnnotationValueWhenRemoveReferencesIsTrue() {
        final String data = """
                <http://onto.fel.cvut.cz/ontologies/application/termit> {
                  <http://onto.fel.cvut.cz/ontologies/application/termit> a <http://www.w3.org/2004/02/skos/core#ConceptScheme> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Subject"@en ;
                    <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Object"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/removed> a <http://www.w3.org/2004/02/skos/core#Concept> ;
                    <http://www.w3.org/2004/02/skos/core#prefLabel> "Removed term"@en .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/object> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .
                  <http://onto.fel.cvut.cz/ontologies/application/termit/removed> <http://www.w3.org/2004/02/skos/core#inScheme> <http://onto.fel.cvut.cz/ontologies/application/termit> .

                  << <http://onto.fel.cvut.cz/ontologies/application/termit/subject> <http://www.w3.org/2004/02/skos/core#broader> <http://onto.fel.cvut.cz/ontologies/application/termit/object> >> <http://onto.fel.cvut.cz/ontologies/application/termit/annotated-by> <http://onto.fel.cvut.cz/ontologies/application/termit/removed>  .
                }
                <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attributes> {
                    <http://onto.fel.cvut.cz/ontologies/application/termit/annotated-by> a <http://onto.fel.cvut.cz/ontologies/application/termit/custom-attribute> ;
                        rdfs:label "Approved"@en ;
                        rdfs:domain <http://www.w3.org/1999/02/22-rdf-syntax-ns#Statement> .
                }
                """;
        transactional(() -> loadData(data));
        final String validationQuery =
                "ASK WHERE { << ?x ?y ?z >> ?ap <http://onto.fel.cvut.cz/ontologies/application/termit/removed> . }";
        assertTrue(em.createNativeQuery(validationQuery, Boolean.class).getSingleResult());

        final Term removed = new Term(URI.create("http://onto.fel.cvut.cz/ontologies/application/termit/removed"));
        removed.setVocabulary(URI.create("http://onto.fel.cvut.cz/ontologies/application/termit"));
        final BeforeTermRemovedEvent evt = new BeforeTermRemovedEvent(
                this, new TermRemovalParams(removed, SubTermRemovalStrategy.CASCADE, true, true));
        transactional(() -> sut.onTermRemoved(evt));
        assertFalse(em.createNativeQuery(validationQuery, Boolean.class).getSingleResult());
    }
}
