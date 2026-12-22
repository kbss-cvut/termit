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
package cz.cvut.kbss.termit.persistence.dao;

import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.jopa.vocabulary.SKOS;
import cz.cvut.kbss.termit.dto.Snapshot;
import cz.cvut.kbss.termit.dto.TermInfo;
import cz.cvut.kbss.termit.dto.listing.TermDto;
import cz.cvut.kbss.termit.environment.Environment;
import cz.cvut.kbss.termit.environment.Generator;
import cz.cvut.kbss.termit.model.Term;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.util.Constants;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.ValueFactory;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static cz.cvut.kbss.termit.environment.Environment.getPrimaryLabel;
import static cz.cvut.kbss.termit.environment.util.ContainsSameEntities.containsSameEntities;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TermDaoSnapshotsTest extends BaseTermDaoTestRunner {

    @BeforeEach
    void setUp() {
        super.setUp();
    }

    @AfterEach
    void tearDown() {
        transactional(() -> Environment.clearRepositoryAndCaches(em));
    }

    @Test
    void findSnapshotsRetrievesSnapshotsOfSpecifiedTermOrderedByCreationDateDescending() {
        enableRdfsInference(em);
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> em.persist(term, descriptorFactory.termDescriptor(vocabulary)));
        final List<Term> snapshots = IntStream.range(0, 5)
                .mapToObj(i -> {
                    final Instant timestamp =
                            Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(i * 2L);
                    return generateSnapshotStub(term, timestamp);
                })
                .collect(Collectors.toList());

        final List<Snapshot> result = sut.findSnapshots(term);
        assertEquals(snapshots.size(), result.size());
        assertThat(result, containsSameEntities(snapshots));
    }

    private Term generateSnapshotStub(Term term, Instant timestamp) {
        return generateSnapshotStub(term, timestamp, true);
    }

    private Term generateSnapshotStub(Term term, Instant timestamp, boolean snapshotVocabulary) {
        final String strTimestamp = timestamp.toString().replace(":", "");
        final Term stub = new Term();
        stub.setUri(URI.create(term.getUri().toString() + "/version/" + strTimestamp));
        stub.setLabel(new MultilingualString(term.getLabel()));
        stub.setDefinition(new MultilingualString(term.getDefinition()));
        stub.setDescription(new MultilingualString(term.getDescription()));
        // This one will simulate a vocabulary snapshot
        final URI vocSnapshotUri = URI.create(vocabulary.getUri().toString() + "/version/" + strTimestamp);
        stub.setVocabulary(vocSnapshotUri);
        stub.setProperties(new HashMap<>());
        if (snapshotVocabulary) {
            transactional(() -> {
                final Vocabulary vocabularySnapshot = Generator.generateVocabulary();
                vocabularySnapshot.setUri(vocSnapshotUri);
                vocabularySnapshot.addRootTerm(stub);
                em.persist(vocabularySnapshot, descriptorFactory.vocabularyDescriptor(vocSnapshotUri));
                stub.setVocabulary(vocabularySnapshot.getUri());
            });
        }
        transactional(() -> {
            em.persist(stub, descriptorFactory.termDescriptor(vocSnapshotUri));
            final Repository repo = em.unwrap(Repository.class);
            try (final RepositoryConnection connection = repo.getConnection()) {
                final ValueFactory vf = connection.getValueFactory();
                final IRI stubIri = vf.createIRI(stub.getUri().toString());
                connection.begin();
                connection.add(
                        stubIri,
                        vf.createIRI(cz.cvut.kbss.termit.util.Vocabulary.s_p_is_version_of_term),
                        vf.createIRI(term.getUri().toString()),
                        vf.createIRI(vocSnapshotUri.toString()));
                connection.add(
                        stubIri,
                        vf.createIRI(cz.cvut.kbss.termit.util.Vocabulary.s_p_has_date_and_time_of_creation_of_version),
                        vf.createLiteral(Date.from(timestamp)),
                        vf.createIRI(vocSnapshotUri.toString()));
                connection.add(
                        stubIri,
                        RDF.TYPE,
                        vf.createIRI(cz.cvut.kbss.termit.util.Vocabulary.s_c_version_of_term),
                        vf.createIRI(vocSnapshotUri.toString()));
                connection.commit();
            }
        });
        return stub;
    }

    @Test
    void findVersionValidAtReturnsLatestSnapshotCreatedBeforeSpecifiedInstant() {
        enableRdfsInference(em);
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> em.persist(term, descriptorFactory.termDescriptor(term)));
        Term expected = null;
        Instant validAt = null;
        Instant timestamp;
        for (int i = 0; i < 5; i++) {
            timestamp = Instant.now().truncatedTo(ChronoUnit.SECONDS).minus((i + 1) * 2L, ChronoUnit.DAYS);
            final Term v = generateSnapshotStub(term, timestamp);
            if (i == 3) {
                expected = v;
                validAt = timestamp.plus(1, ChronoUnit.HOURS);
            }
        }

        final Optional<Term> result = sut.findVersionValidAt(term.getUri(), validAt);
        assertTrue(result.isPresent());
        assertEquals(expected, result.get());
    }

    @Test
    void findVersionValidAtReturnsNullWhenNoSnapshotAtSpecifiedInstantExists() {
        enableRdfsInference(em);
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> em.persist(term, descriptorFactory.termDescriptor(term)));
        IntStream.range(0, 5).forEach(i -> {
            final Instant timestamp =
                    Instant.now().truncatedTo(ChronoUnit.SECONDS).minus((i + 1) * 2L, ChronoUnit.HOURS);
            generateSnapshotStub(term, timestamp);
        });

        final Optional<Term> result =
                sut.findVersionValidAt(term.getUri(), Instant.now().minus(1, ChronoUnit.DAYS));
        assertNotNull(result);
        assertFalse(result.isPresent());
    }

    @Test
    void findAllFromVocabularyDoesNotIncludeSnapshotsInResult() {
        enableRdfsInference(em);
        final Term term = generateTermWithSnapshot();

        final List<TermDto> result = sut.findAll(vocabulary, Constants.DEFAULT_PAGE_SPEC, null);
        assertEquals(Collections.singletonList(new TermDto(term)), result);
    }

    private Term generateTermWithSnapshot() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(vocabulary));
            vocabulary.addRootTerm(term);
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
        });
        generateSnapshotStub(term, Instant.now());
        return term;
    }

    @Test
    void findAllRootsDoesNotIncludeSnapshotsInResult() {
        enableRdfsInference(em);
        final Term term = generateTermWithSnapshot();

        final List<TermDto> result = sut.findAllRoots(vocabulary, Constants.DEFAULT_PAGE_SPEC, Collections.emptySet());
        assertEquals(Collections.singletonList(new TermDto(term)), result);
    }

    @Test
    void findAllRootsWithIncludedDoesNotIncludeSnapshotsInResult() {
        enableRdfsInference(em);
        final Term term = generateTermWithSnapshot();

        final List<TermDto> result = sut.findAllRoots(Constants.DEFAULT_PAGE_SPEC, Collections.emptySet());
        assertThat(result, hasItem(new TermDto(term)));
        assertTrue(
                result.stream().noneMatch(dto -> dto.hasType(cz.cvut.kbss.termit.util.Vocabulary.s_c_version_of_term)));
    }

    @Test
    void findAllRootsInVocabulariesDoesNotIncludeSnapshotsInResult() {
        enableRdfsInference(em);
        final Term term = generateTermWithSnapshot();

        final List<TermDto> result = sut.findAllRootsInVocabularies(
                List.of(vocabulary.getUri()), Constants.DEFAULT_PAGE_SPEC, Collections.emptySet());
        assertEquals(Collections.singletonList(new TermDto(term)), result);
    }

    @Test
    void findAllBySearchStringDoesNotIncludeSnapshotsInResult() {
        enableRdfsInference(em);
        final Term term = generateTermWithSnapshot();

        final List<TermDto> result = sut.findAll(getPrimaryLabel(term), Constants.DEFAULT_PAGE_SPEC);
        assertEquals(Collections.singletonList(new TermDto(term)), result);
    }

    @Test
    void findVersionValidAtLoadsInferredRelationshipsForFoundSnapshot() {
        enableRdfsInference(em);
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final Term related = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(vocabulary));
            em.persist(related, descriptorFactory.termDescriptor(vocabulary));
        });
        transactional(() -> {
            term.addRelatedTerm(new TermInfo(related));
            em.merge(term, descriptorFactory.termDescriptor(term));
            Generator.simulateInferredRelationship(term, Collections.singleton(related), SKOS.RELATED, em);
        });
        final Instant timestamp = Instant.now().truncatedTo(ChronoUnit.SECONDS).minus(1, ChronoUnit.DAYS);
        final Term termSnapshot = generateSnapshotStub(term, timestamp);
        final Term relatedSnapshot = generateSnapshotStub(related, timestamp, false);
        transactional(() -> {
            final Term updateSnapshot = em.find(Term.class, termSnapshot.getUri());
            updateSnapshot.addRelatedTerm(new TermInfo(relatedSnapshot));
            em.merge(updateSnapshot, descriptorFactory.termDescriptor(updateSnapshot));
        });

        final Optional<Term> termSnapshotResult = sut.findVersionValidAt(term.getUri(), Instant.now());
        final Optional<Term> relatedSnapshotResult = sut.findVersionValidAt(related.getUri(), Instant.now());
        assertTrue(termSnapshotResult.isPresent());
        assertTrue(relatedSnapshotResult.isPresent());

        assertThat(termSnapshotResult.get().getRelated(), hasItem(new TermInfo(relatedSnapshot)));
        assertThat(relatedSnapshotResult.get().getInverseRelated(), hasItem(new TermInfo(termSnapshot)));
    }
}
