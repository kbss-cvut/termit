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
package cz.cvut.kbss.termit.service.repository;

import cz.cvut.kbss.jopa.model.EntityManager;
import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.jopa.model.descriptors.EntityDescriptor;
import cz.cvut.kbss.jopa.vocabulary.SKOS;
import cz.cvut.kbss.termit.dto.TermInfo;
import cz.cvut.kbss.termit.dto.listing.TermDto;
import cz.cvut.kbss.termit.environment.Environment;
import cz.cvut.kbss.termit.environment.Generator;
import cz.cvut.kbss.termit.event.BeforeTermRemovedEvent;
import cz.cvut.kbss.termit.exception.AssetRemovalException;
import cz.cvut.kbss.termit.exception.ResourceExistsException;
import cz.cvut.kbss.termit.exception.UnsupportedOperationException;
import cz.cvut.kbss.termit.exception.ValidationException;
import cz.cvut.kbss.termit.model.CustomAttribute;
import cz.cvut.kbss.termit.model.Term;
import cz.cvut.kbss.termit.model.UserAccount;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.model.assignment.DefinitionalOccurrenceTarget;
import cz.cvut.kbss.termit.model.assignment.TermDefinitionalOccurrence;
import cz.cvut.kbss.termit.model.assignment.TermOccurrence;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection;
import cz.cvut.kbss.termit.model.selector.TextPositionSelector;
import cz.cvut.kbss.termit.persistence.context.DescriptorFactory;
import cz.cvut.kbss.termit.service.BaseServiceTestRunner;
import cz.cvut.kbss.termit.service.repository.removal.SubTermRemovalStrategy;
import cz.cvut.kbss.termit.service.repository.removal.TermRemovalParams;
import cz.cvut.kbss.termit.service.term.TermOccurrenceCleanupListener;
import cz.cvut.kbss.termit.util.Constants;
import org.eclipse.rdf4j.model.ValueFactory;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static cz.cvut.kbss.termit.environment.Generator.generateTermWithId;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.hamcrest.Matchers.emptyCollectionOf;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class TermRepositoryServiceTest extends BaseServiceTestRunner {

    @Autowired
    private EntityManager em;

    @Autowired
    private DescriptorFactory descriptorFactory;

    @Autowired
    private TermRepositoryService sut;

    @MockitoSpyBean
    private TermOccurrenceCleanupListener termOccurrenceCleanupListener;

    @MockitoSpyBean
    private ApplicationEventPublisher applicationEventPublisher;

    private UserAccount user;
    private Vocabulary vocabulary;
    private Vocabulary childVocabulary;

    @BeforeEach
    void setUp() {
        this.user = Generator.generateUserAccountWithPassword();
        transactional(() -> em.persist(user));
        Environment.setCurrentUser(user);

        this.vocabulary = Generator.generateVocabularyWithId();
        this.childVocabulary = Generator.generateVocabularyWithId();
        childVocabulary.setImportedVocabularies(Collections.singleton(vocabulary.getUri()));
        transactional(() -> {
            em.persist(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            em.persist(childVocabulary, descriptorFactory.vocabularyDescriptor(childVocabulary));
        });
    }

    @AfterEach
    void tearDown() {
        transactional(() -> Environment.clearRepositoryAndCaches(em));
        Mockito.reset(applicationEventPublisher, termOccurrenceCleanupListener);
    }

    @Test
    void persistThrowsUnsupportedOperationException() {
        assertThrows(UnsupportedOperationException.class, () -> sut.persist(Generator.generateTerm()));
    }

    @Test
    void addTermToVocabularySavesTermAsRoot() {
        final Term term = Generator.generateTermWithId();

        transactional(() -> sut.addRootTermToVocabulary(term, vocabulary));

        readOnlyTransactional(() -> {
            // Need to put in transaction, otherwise EM delegate is closed after find and lazy loading of glossary terms
            // does not work
            final Vocabulary result = em.find(Vocabulary.class, vocabulary.getUri());
            assertNotNull(result);
            assertTrue(result.getRootTerms().contains(term.getUri()));
        });
    }

    @Test
    void addTermToVocabularyGeneratesTermIdentifierWhenItIsNotSet() {
        final Term term = Generator.generateTerm();
        transactional(() -> sut.addRootTermToVocabulary(term, vocabulary));

        assertNotNull(term.getUri());
        final Term result = em.find(Term.class, term.getUri());
        assertNotNull(result);
    }

    @Test
    void addTermToVocabularyAddsTermIntoVocabularyContext() {
        final Term term = Generator.generateTermWithId();

        transactional(() -> sut.addRootTermToVocabulary(term, vocabulary));

        final Term result = em.find(Term.class, term.getUri(), descriptorFactory.termDescriptor(vocabulary));
        assertEquals(term, result);
    }

    @Test
    void addTermToVocabularyThrowsValidationExceptionWhenTermNameIsBlank() {
        final Term term = Generator.generateTerm();
        term.setUri(Generator.generateUri());
        term.getLabel().remove(Environment.LANGUAGE);

        final ValidationException exception =
                assertThrows(ValidationException.class, () -> sut.addRootTermToVocabulary(term, vocabulary));
        assertThat(
                exception.getMessage(), containsString("label in the primary vocabulary language must not be blank"));
    }

    @Test
    void addTermToVocabularyThrowsResourceExistsExceptionWhenAnotherTermWithIdenticalAlreadyIriExists() {
        final Term term1 = Generator.generateTerm();
        URI uri = Generator.generateUri();
        term1.setUri(uri);
        sut.addRootTermToVocabulary(term1, vocabulary);

        final Term term2 = Generator.generateTerm();
        term2.setUri(uri);
        assertThrows(ResourceExistsException.class, () -> sut.addRootTermToVocabulary(term2, vocabulary));
    }

    @Test
    void addRootTermDoesNotRewriteExistingTermsInVocabulary() {
        final Term existing = Generator.generateTermWithId();
        final Term newOne = Generator.generateTermWithId();
        transactional(() -> {
            vocabulary.addRootTerm(existing);
            em.persist(existing, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
        });

        // Simulate lazily loaded detached root terms
        vocabulary.setRootTerms(null);

        transactional(() -> sut.addRootTermToVocabulary(newOne, vocabulary));

        // Run in transaction to allow lazy fetch of root terms
        readOnlyTransactional(() -> {
            final Vocabulary result = em.find(Vocabulary.class, vocabulary.getUri());
            assertNotNull(result);
            assertThat(result.getRootTerms(), hasItems(existing.getUri(), newOne.getUri()));
        });
    }

    @Test
    void addChildTermCreatesSubTermForSpecificTerm() {
        final Term parent = Generator.generateTermWithId();
        // This is normally inferred
        parent.setVocabulary(vocabulary.getUri());
        final Term child = Generator.generateTermWithId();
        transactional(() -> {
            vocabulary.addRootTerm(parent);
            em.persist(parent, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
        });

        transactional(() -> sut.addChildTerm(child, parent));

        Term result = em.find(Term.class, child.getUri());
        assertNotNull(result);
        assertEquals(Collections.singleton(new TermInfo(parent)), result.getParentTerms());
    }

    @Test
    void addChildTermGeneratesIdentifierWhenItIsNotSet() {
        final Term parent = Generator.generateTermWithId();
        final Term child = Generator.generateTerm();
        transactional(() -> {
            vocabulary.addRootTerm(parent);
            parent.setVocabulary(vocabulary.getUri());
            em.persist(parent, descriptorFactory.termDescriptor(vocabulary.getUri()));
            em.merge(vocabulary);
        });

        // This is normally inferred
        parent.setVocabulary(vocabulary.getUri());
        sut.addChildTerm(child, parent);
        assertNotNull(child.getUri());
        final Term result = em.find(Term.class, child.getUri());
        assertNotNull(result);
    }

    @Test
    void addChildTermDoesNotAddTermDirectlyIntoGlossary() {
        final Term parent = Generator.generateTermWithId();
        final Term child = Generator.generateTermWithId();
        transactional(() -> {
            vocabulary.addRootTerm(parent);
            parent.setVocabulary(vocabulary.getUri());
            em.persist(parent, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary);
        });

        // This is normally inferred
        parent.setVocabulary(vocabulary.getUri());
        sut.addChildTerm(child, parent);
        em.getEntityManagerFactory().getCache().evictAll();
        final Vocabulary result = em.find(Vocabulary.class, vocabulary.getUri());
        assertEquals(1, result.getRootTerms().size());
        assertTrue(result.getRootTerms().contains(parent.getUri()));
        assertFalse(result.getRootTerms().contains(child.getUri()));
        assertNotNull(em.find(Term.class, child.getUri()));
    }

    @Test
    void addChildTermPersistsTermIntoVocabularyContext() {
        final Term parent = Generator.generateTermWithId();
        parent.setVocabulary(vocabulary.getUri());
        final Term child = Generator.generateTermWithId();
        transactional(() -> {
            vocabulary.addRootTerm(parent);
            em.persist(parent, descriptorFactory.termDescriptor(vocabulary.getUri()));
            em.merge(vocabulary);
        });

        transactional(() -> sut.addChildTerm(child, parent));
        final Term result = em.find(Term.class, child.getUri(), descriptorFactory.termDescriptor(vocabulary));
        assertEquals(child, result);
    }

    @Test
    void addChildThrowsResourceExistsExceptionWhenTermWithIdenticalIdentifierAlreadyExists() {
        final Term existing = Generator.generateTermWithId();
        final Term parent = Generator.generateTermWithId(vocabulary.getUri());
        final Term child = Generator.generateTerm();
        child.setUri(existing.getUri());
        transactional(() -> {
            vocabulary.addRootTerm(parent);
            em.persist(existing);
            em.persist(parent);
            em.merge(vocabulary);
        });

        assertThrows(ResourceExistsException.class, () -> sut.addChildTerm(child, parent));
    }

    @Test
    void updateUpdatesTermWithParent() {
        final Term t = Generator.generateTermWithId();
        vocabulary.addRootTerm(t);
        t.setVocabulary(vocabulary.getUri());
        final Term childOne = Generator.generateTermWithId();
        childOne.addParentTerm(t);
        childOne.setVocabulary(vocabulary.getUri());
        final Term termTwo = Generator.generateTermWithId();
        vocabulary.addRootTerm(termTwo);
        termTwo.setVocabulary(vocabulary.getUri());
        transactional(() -> {
            em.persist(t, descriptorFactory.termDescriptor(vocabulary));
            em.persist(termTwo, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
        });
        transactional(() -> em.persist(childOne, descriptorFactory.termDescriptor(vocabulary)));

        childOne.setParentTerms(Collections.singleton(new TermInfo(termTwo)));
        final String newLabel = "new term label";
        childOne.getLabel().set(Environment.LANGUAGE, newLabel);
        // This is normally inferred
        childOne.setVocabulary(vocabulary.getUri());
        transactional(() -> sut.update(childOne));
        final Term result = em.find(Term.class, childOne.getUri());
        assertEquals(newLabel, result.getLabel().get(Environment.LANGUAGE));
        assertEquals(Collections.singleton(new TermInfo(termTwo)), result.getParentTerms());
    }

    @Test
    void updateThrowsValidationExceptionForEmptyTermLabel() {
        final Term t = Generator.generateTermWithId(vocabulary.getUri());
        vocabulary.addRootTerm(t);
        vocabulary.addRootTerm(t);
        transactional(() -> {
            em.persist(t);
            em.merge(vocabulary);
        });

        t.getLabel().remove(vocabulary.getPrimaryLanguage());
        assertThrows(ValidationException.class, () -> sut.update(t));
    }

    @Test
    void updateRemovesTermFromRootTermsWhenParentIsSetForIt() {
        final Term parent = Generator.generateTermWithId();
        parent.setVocabulary(vocabulary.getUri());
        final Term child = Generator.generateTermWithId();
        child.setVocabulary(vocabulary.getUri());
        transactional(() -> {
            vocabulary.addRootTerm(parent);
            vocabulary.addRootTerm(child);
            em.persist(parent, descriptorFactory.termDescriptor(vocabulary));
            em.persist(child, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
        });
        child.addParentTerm(parent);
        // This is normally inferred
        child.setVocabulary(vocabulary.getUri());
        sut.update(child);

        final Vocabulary result =
                em.find(Vocabulary.class, vocabulary.getUri(), descriptorFactory.vocabularyDescriptor(vocabulary));
        assertThat(result.getRootTerms(), hasItem(parent.getUri()));
        assertThat(result.getRootTerms(), not(hasItem(child.getUri())));
    }

    @Test
    void updateAddsTermToRootTermsWhenParentIsRemovedFromIt() {
        final Term parent = Generator.generateTermWithId();
        parent.setVocabulary(vocabulary.getUri());
        final Term child = Generator.generateTermWithId();
        child.setVocabulary(vocabulary.getUri());
        child.addParentTerm(parent);
        transactional(() -> {
            vocabulary.addRootTerm(parent);
            em.persist(parent, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
        });
        transactional(() -> em.persist(child, descriptorFactory.termDescriptor(vocabulary)));
        child.setParentTerms(null);
        sut.update(child);

        final Vocabulary result =
                em.find(Vocabulary.class, vocabulary.getUri(), descriptorFactory.vocabularyDescriptor(vocabulary));
        assertThat(result.getRootTerms(), hasItems(parent.getUri(), child.getUri()));
    }

    @Test
    void addChildTermAllowsAddingChildTermToDifferentVocabularyThanParent() {
        final Term parentTerm = generateParentTermFromDifferentVocabulary();
        final Term childTerm = Generator.generateTermWithId();
        childTerm.setVocabulary(childVocabulary.getUri());

        sut.addChildTerm(childTerm, parentTerm);
        final Term result = em.find(Term.class, childTerm.getUri(), descriptorFactory.termDescriptor(childVocabulary));
        assertEquals(childTerm, result);
        assertEquals(childVocabulary.getUri(), childTerm.getVocabulary());
        final Vocabulary childVocabulary = em.find(
                Vocabulary.class,
                this.childVocabulary.getUri(),
                descriptorFactory.vocabularyDescriptor(this.childVocabulary));
        assertThat(childVocabulary.getRootTerms(), hasItem(childTerm.getUri()));
    }

    private Term generateParentTermFromDifferentVocabulary() {
        final Term parentTerm = Generator.generateTermWithId();

        transactional(() -> {
            parentTerm.setVocabulary(vocabulary.getUri());
            vocabulary.addRootTerm(parentTerm);
            em.persist(parentTerm, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
        });
        // This is normally inferred
        parentTerm.setVocabulary(vocabulary.getUri());
        return parentTerm;
    }

    @Test
    void addChildTermUsesTermVocabularyNamespaceWhenGeneratingUri() {
        final Term parentTerm = generateParentTermFromDifferentVocabulary();
        final Term childTerm = Generator.generateTerm();
        childTerm.setVocabulary(childVocabulary.getUri());
        sut.addChildTerm(childTerm, parentTerm);

        assertThat(childTerm.getUri().toString(), startsWith(childVocabulary.getPreferredNamespaceUri()));
    }

    @Test
    void addChildTermSetsItAsVocabularyRootTermWhenParentIsFromDifferentVocabulary() {
        final Term parentTerm = generateParentTermFromDifferentVocabulary();
        final Term childTerm = Generator.generateTermWithId();
        childTerm.setVocabulary(childVocabulary.getUri());
        sut.addChildTerm(childTerm, parentTerm);

        assertThat(
                sut.findAllRoots(childVocabulary, Constants.DEFAULT_PAGE_SPEC, Collections.emptyList()),
                hasItem(new TermDto(childTerm)));
        final Vocabulary result = em.find(Vocabulary.class, childVocabulary.getUri());
        assertTrue(result.getRootTerms().contains(childTerm.getUri()));
    }

    @Test
    void updateAddsTermToGlossaryRootTermsWhenNewParentIsFromDifferentVocabulary() {
        final Term newParentTerm = generateParentTermFromDifferentVocabulary();
        final Term oldParentTerm = Generator.generateTermWithId();
        oldParentTerm.setVocabulary(childVocabulary.getUri());
        final Term childTerm = Generator.generateTermWithId();
        childTerm.addParentTerm(oldParentTerm);
        childTerm.setVocabulary(childVocabulary.getUri());
        transactional(() -> {
            childVocabulary.addRootTerm(oldParentTerm);
            em.persist(oldParentTerm, descriptorFactory.termDescriptor(childVocabulary));
            em.merge(childVocabulary, descriptorFactory.vocabularyDescriptor(childVocabulary));
        });
        transactional(() -> em.persist(childTerm, descriptorFactory.termDescriptor(childVocabulary)));

        em.getEntityManagerFactory().getCache().evictAll();
        childTerm.setExternalParentTerms(Collections.singleton(new TermInfo(newParentTerm)));
        sut.update(childTerm);
        assertTrue(sut.findAllRoots(childVocabulary, Constants.DEFAULT_PAGE_SPEC, Collections.emptyList())
                .contains(new TermDto(childTerm)));
        final Vocabulary result = em.find(Vocabulary.class, childVocabulary.getUri());
        assertTrue(result.getRootTerms().contains(childTerm.getUri()));
    }

    @Test
    void removeRemovesNonReferencedNonOccurringTerm() {
        final Vocabulary vocabulary = Generator.generateVocabularyWithId();
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> {
            em.persist(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            em.persist(term, descriptorFactory.termDescriptor(term));
        });
        sut.remove(term);
        final Term result = em.find(Term.class, term.getUri());
        assertNull(result);
    }

    @Test
    void removeWithParamsReconnectsChildrenToParents() {
        final Term parent = Generator.generateTermWithId(vocabulary.getUri());
        final Term toRemove = Generator.generateTermWithId(vocabulary.getUri());
        final Term child = Generator.generateTermWithId(vocabulary.getUri());

        transactional(() -> sut.addRootTermToVocabulary(parent, vocabulary));
        transactional(() -> sut.addChildTerm(toRemove, parent));
        transactional(() -> sut.addChildTerm(child, toRemove));
        transactional(() -> em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary)));

        sut.remove(new TermRemovalParams(toRemove, SubTermRemovalStrategy.RECONNECT, false, false));

        final Term updatedParent = sut.findRequired(parent.getUri());
        assertFalse(
                updatedParent.getSubTerms().stream().anyMatch(new TermInfo(toRemove)::equals),
                "Term to remove must be removed from its parent");
        assertTrue(
                updatedParent.getSubTerms().stream().anyMatch(new TermInfo(child)::equals),
                "Child of removed term must be reconnected to the parent");
    }

    @Test
    void removeWithParamsCascadesToNestedChildren() {
        final Term parent = Generator.generateTermWithId(vocabulary.getUri());
        final Term child = Generator.generateTermWithId(vocabulary.getUri());
        final Term grandChild = Generator.generateTermWithId(vocabulary.getUri());

        transactional(() -> sut.addRootTermToVocabulary(parent, vocabulary));
        transactional(() -> sut.addChildTerm(child, parent));
        transactional(() -> sut.addChildTerm(grandChild, child));

        // verify setup
        assertNotNull(em.find(Term.class, parent.getUri()));
        assertNotNull(em.find(Term.class, child.getUri()));
        assertNotNull(em.find(Term.class, grandChild.getUri()));

        // remove parent and all children
        sut.remove(new TermRemovalParams(parent, SubTermRemovalStrategy.CASCADE, false, true));

        assertNull(em.find(Term.class, parent.getUri()));
        assertNull(em.find(Term.class, child.getUri()));
        assertNull(em.find(Term.class, grandChild.getUri()));
        final Vocabulary result =
                em.find(Vocabulary.class, vocabulary.getUri(), descriptorFactory.vocabularyDescriptor(vocabulary));
        assertTrue(result.getRootTerms().isEmpty());
    }

    /**
     * Prepares and persists term with definition containing an occurrence of other therm.
     *
     * @param occurrenceUri the URI to use for the created occurrence
     * @param suggested whether the occurrence should be marked as suggested
     * @return the occurring term
     */
    private Term prepareTermWithOccurrence(URI occurrenceUri, boolean suggested) {
        enableRdfsInference(em);

        final Term toRemove = Generator.generateTermWithId(vocabulary.getUri());
        final Term referencing = Generator.generateTermWithId(vocabulary.getUri());

        toRemove.setVocabulary(vocabulary.getUri());
        vocabulary.addRootTerm(referencing);
        vocabulary.addRootTerm(toRemove);

        final TermOccurrence occ =
                new TermDefinitionalOccurrence(toRemove.getUri(), new DefinitionalOccurrenceTarget(referencing));
        if (suggested) {
            occ.addType(cz.cvut.kbss.termit.util.Vocabulary.s_c_suggested_term_occurrence);
        }
        occ.getTarget().setSelectors(Set.of(new TextPositionSelector(0, 10)));
        occ.setUri(occurrenceUri);

        transactional(() -> {
            em.persist(toRemove, descriptorFactory.termDescriptor(toRemove));
            em.persist(referencing, descriptorFactory.termDescriptor(referencing));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            em.persist(occ);
            em.persist(occ.getTarget());
        });

        return sut.findRequired(toRemove.getUri());
    }

    @Test
    void removeWithParamsRemovesSuggestedOccurrencesWhenRemoveOccurrencesIsTrue() {
        final URI occurrenceUri = Generator.generateUri();
        final Term toRemove = prepareTermWithOccurrence(occurrenceUri, true);

        transactional(() -> {
            sut.remove(new TermRemovalParams(toRemove, SubTermRemovalStrategy.FAIL, true, false));
            assertNotNull(
                    em.find(TermDefinitionalOccurrence.class, occurrenceUri),
                    "Occurrences must remain until the outer transaction commits");
            verify(termOccurrenceCleanupListener, never()).onTermRemoved(any());
        });
        verify(termOccurrenceCleanupListener).onTermRemoved(any());
        assertNull(em.find(Term.class, toRemove.getUri()));
        assertNull(em.find(TermDefinitionalOccurrence.class, occurrenceUri));
    }

    @Test
    void removeWithParamsRemovesConfirmedOccurrencesWhenRemoveOccurrencesIsTrue() {
        final URI occurrenceUri = Generator.generateUri();
        final Term toRemove = prepareTermWithOccurrence(occurrenceUri, false);

        transactional(() -> {
            sut.remove(new TermRemovalParams(toRemove, SubTermRemovalStrategy.FAIL, true, false));
            assertNotNull(
                    em.find(TermDefinitionalOccurrence.class, occurrenceUri),
                    "Occurrences must remain until the outer transaction commits");
            verify(termOccurrenceCleanupListener, never()).onTermRemoved(any());
        });
        verify(termOccurrenceCleanupListener).onTermRemoved(any());
        assertNull(em.find(Term.class, toRemove.getUri()));
        assertNull(em.find(TermDefinitionalOccurrence.class, occurrenceUri));
    }

    @Test
    void removeWithParamsThrowsWhenConfirmedOccurrencesExistAndRemoveOccurrencesIsFalse() {
        final URI occurrenceUri = Generator.generateUri();
        final Term toRemove = prepareTermWithOccurrence(occurrenceUri, false);

        final AssetRemovalException exception = assertThrows(
                AssetRemovalException.class,
                () -> sut.remove(new TermRemovalParams(toRemove, SubTermRemovalStrategy.FAIL, false, false)));

        verify(termOccurrenceCleanupListener, never()).onTermRemoved(any());
        assertEquals("error.term.remove.annotationsExist", exception.getMessageId());
        assertNotNull(em.find(Term.class, toRemove.getUri()));
        assertNotNull(em.find(TermDefinitionalOccurrence.class, occurrenceUri));
    }

    @Test
    void removeWithParamsDoesNotRemoveOccurrencesWhenOuterTransactionRollsBack() {
        final URI occurrenceUri = Generator.generateUri();
        final Term toRemove = prepareTermWithOccurrence(occurrenceUri, false);

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            sut.remove(new TermRemovalParams(toRemove, SubTermRemovalStrategy.FAIL, true, false));
            status.setRollbackOnly();
        });

        assertNotNull(em.find(Term.class, toRemove.getUri()));
        assertNotNull(em.find(TermDefinitionalOccurrence.class, occurrenceUri));
    }

    /**
     * Prepares and persists two terms referencing each other
     *
     * @return the created terms
     */
    private List<Term> prepareTermsWithRelationship() {
        final Term toRemove = Generator.generateTermWithId(vocabulary.getUri());
        final Term related = Generator.generateTermWithId(vocabulary.getUri());
        toRemove.setVocabulary(vocabulary.getUri());
        related.setVocabulary(vocabulary.getUri());
        vocabulary.addRootTerm(toRemove);
        vocabulary.addRootTerm(related);

        transactional(() -> {
            em.persist(toRemove, descriptorFactory.termDescriptor(vocabulary));
            em.persist(related, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            generateRelatedInverse(toRemove, related, Environment.BASE_URI + "/example-custom-attribute");
            generateRelatedInverse(related, toRemove, Environment.BASE_URI + "/different-example-custom-attribute");
        });

        return List.of(sut.findRequired(toRemove.getUri()), sut.findRequired(related.getUri()));
    }

    @Test
    void removeWithParamsThrowsWhenTermRelationshipsExistAndRemoveRelationshipsIsFalse() {
        final List<Term> terms = prepareTermsWithRelationship();
        final Term toRemove = terms.getFirst();
        final Term related = terms.getLast();
        assertNotEquals(toRemove, related);

        final AssetRemovalException exception = assertThrows(
                AssetRemovalException.class,
                () -> sut.remove(new TermRemovalParams(toRemove, SubTermRemovalStrategy.FAIL, false, false)));
        assertEquals("error.term.remove.relationshipsExist", exception.getMessageId());
        // none of the terms must be removed because of the exception
        assertNotNull(em.find(Term.class, toRemove.getUri()));
        assertNotNull(em.find(Term.class, related.getUri()));
    }

    @Test
    void removeWithParamsRemovesTermRelationshipsWhenRemoveRelationshipsIsTrue() {
        final List<Term> terms = prepareTermsWithRelationship();
        final Term toRemove = terms.getFirst();
        final Term related = terms.getLast();
        assertNotEquals(toRemove, related);

        sut.remove(new TermRemovalParams(toRemove, SubTermRemovalStrategy.FAIL, false, true));

        assertNull(em.find(Term.class, toRemove.getUri()), "The term must be removed");
        assertNotNull(em.find(Term.class, related.getUri()), "The other term must not be removed");
    }

    @Test
    void removeWithParamsPromotesChildToRootTermWhenItsParentRootTermIsRemoved() {
        final Term root = Generator.generateTermWithId(vocabulary.getUri());
        final Term child = Generator.generateTermWithId(vocabulary.getUri());
        final Term childB = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> sut.addRootTermToVocabulary(root, vocabulary));
        transactional(() -> sut.addChildTerm(child, root));
        transactional(() -> sut.addChildTerm(childB, root));

        sut.remove(new TermRemovalParams(root, SubTermRemovalStrategy.RECONNECT, false, false));

        final Vocabulary result =
                em.find(Vocabulary.class, vocabulary.getUri(), descriptorFactory.vocabularyDescriptor(vocabulary));
        assertTrue(
                result.getRootTerms().contains(child.getUri()), "Child of removed root term must become a root term");
        assertTrue(
                result.getRootTerms().contains(childB.getUri()),
                "Second child of removed root term must become a root term");
    }

    private void generateRelatedInverse(Term term, Term related, String property) {
        final Repository repo = em.unwrap(Repository.class);
        try (final RepositoryConnection conn = repo.getConnection()) {
            final ValueFactory vf = conn.getValueFactory();
            conn.add(
                    vf.createIRI(related.getUri().toString()),
                    vf.createIRI(property),
                    vf.createIRI(term.getUri().toString()),
                    vf.createIRI(related.getVocabulary().toString()));
        }
    }

    @Test
    void updateDifferentiatesAssertedAndInverseRelatedTermsBeforeMergingStateIntoRepository() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final Term related = Generator.generateTermWithId(vocabulary.getUri());
        final Term inverseRelated = Generator.generateTermWithId(vocabulary.getUri());
        term.setVocabulary(vocabulary.getUri());
        related.setVocabulary(vocabulary.getUri());
        vocabulary.addRootTerm(term);
        transactional(() -> {
            em.persist(related, descriptorFactory.termDescriptor(vocabulary));
            em.persist(term, descriptorFactory.termDescriptor(vocabulary));
            em.persist(inverseRelated, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            generateRelatedInverse(term, inverseRelated, SKOS.RELATED);
        });
        // Assign the term separately so that it already exists in the repository
        transactional(() -> {
            term.addRelatedTerm(new TermInfo(related));
            em.merge(term, descriptorFactory.termDescriptor(vocabulary));
        });

        term.addRelatedTerm(new TermInfo(inverseRelated));
        term.getLabel().set("cs", "Test aktualizace");
        sut.update(term);

        final Term result = em.find(Term.class, term.getUri());
        assertEquals(Collections.singleton(new TermInfo(related)), result.getRelated());
    }

    @Test
    void updateDeletesRelatedRelationshipFromOtherSideWhenItWasRemovedFromTargetTerm() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final Term inverseRelated = Generator.generateTermWithId(vocabulary.getUri());
        term.setVocabulary(vocabulary.getUri());
        vocabulary.addRootTerm(term);
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(vocabulary));
            em.persist(inverseRelated, descriptorFactory.termDescriptor(vocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            generateRelatedInverse(term, inverseRelated, SKOS.RELATED);
        });

        term.setRelated(Collections.emptySet());
        sut.update(term);
        final Term inverseResult = em.find(Term.class, inverseRelated.getUri());
        assertThat(inverseResult.getRelated(), anyOf(emptyCollectionOf(TermInfo.class), nullValue()));
    }

    @Test
    void updatesDeletesRelatedMatchRelationshipFromOtherSideWhenItWasRemovedFromTargetTerm() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final Term inverseRelatedMatch = Generator.generateTermWithId(childVocabulary.getUri());
        term.setVocabulary(vocabulary.getUri());
        vocabulary.addRootTerm(term);
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(vocabulary));
            em.persist(inverseRelatedMatch, descriptorFactory.termDescriptor(childVocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            generateRelatedInverse(term, inverseRelatedMatch, SKOS.RELATED_MATCH);
        });

        term.setRelatedMatch(Collections.emptySet());
        sut.update(term);
        final Term inverseResult = em.find(Term.class, inverseRelatedMatch.getUri());
        assertThat(inverseResult.getRelatedMatch(), anyOf(emptyCollectionOf(TermInfo.class), nullValue()));
    }

    @Test
    void updateDeletesExactMatchRelationshipsFromOtherSideWhenItWasRemovedFromTargetTerm() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final Term inverseExactMatch = Generator.generateTermWithId(childVocabulary.getUri());
        term.setVocabulary(vocabulary.getUri());
        vocabulary.addRootTerm(term);
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(vocabulary));
            em.persist(inverseExactMatch, descriptorFactory.termDescriptor(childVocabulary));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            generateRelatedInverse(term, inverseExactMatch, SKOS.EXACT_MATCH);
        });

        term.setExactMatchTerms(Collections.emptySet());
        sut.update(term);
        final Term inverseResult = em.find(Term.class, inverseExactMatch.getUri());
        assertThat(inverseResult.getExactMatchTerms(), anyOf(emptyCollectionOf(TermInfo.class), nullValue()));
    }

    @Test
    void preUpdateSplitsExternalAndInternalTermParents() {
        final Term term = Generator.generateTermWithId(childVocabulary.getUri());
        term.setVocabulary(childVocabulary.getUri());
        final Term internalParent = Generator.generateTermWithId(childVocabulary.getUri());
        internalParent.setVocabulary(childVocabulary.getUri());
        final Term externalParent = Generator.generateTermWithId(vocabulary.getUri());
        externalParent.setVocabulary(vocabulary.getUri());
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(term));
            em.persist(internalParent, descriptorFactory.termDescriptor(internalParent));
            em.persist(externalParent, descriptorFactory.termDescriptor(externalParent));
        });

        term.setParentTerms(new HashSet<>(Arrays.asList(new TermInfo(internalParent), new TermInfo(externalParent))));
        sut.update(term);

        final Term result = em.find(Term.class, term.getUri());
        assertThat(result.getParentTerms(), hasItem(new TermInfo(internalParent)));
        assertThat(result.getExternalParentTerms(), hasItem(new TermInfo(externalParent)));
    }

    @Test
    void addRootTermToVocabularySplitsExternalAndInternalTermParents() {
        final Term term = Generator.generateTermWithId(childVocabulary.getUri());
        term.setVocabulary(childVocabulary.getUri());
        final Term externalParent = Generator.generateTermWithId(vocabulary.getUri());
        externalParent.setVocabulary(vocabulary.getUri());
        transactional(() -> em.persist(externalParent, descriptorFactory.termDescriptor(externalParent)));

        term.setParentTerms(Collections.singleton(new TermInfo(externalParent)));
        sut.addRootTermToVocabulary(term, childVocabulary);

        final Term result = em.find(Term.class, term.getUri());
        assertThat(result.getExternalParentTerms(), hasItem(new TermInfo(externalParent)));
    }

    @Test
    void addChildTermSplitsExternalAndInternalTermParents() {
        final Term term = Generator.generateTermWithId(childVocabulary.getUri());
        term.setVocabulary(childVocabulary.getUri());
        final Term internalParent = Generator.generateTermWithId(childVocabulary.getUri());
        internalParent.setVocabulary(childVocabulary.getUri());
        final Term externalParent = Generator.generateTermWithId(vocabulary.getUri());
        externalParent.setVocabulary(vocabulary.getUri());
        transactional(() -> {
            em.persist(internalParent, descriptorFactory.termDescriptor(internalParent));
            em.persist(externalParent, descriptorFactory.termDescriptor(externalParent));
        });

        term.setParentTerms(new HashSet<>(List.of(new TermInfo(internalParent), new TermInfo(externalParent))));
        sut.addChildTerm(term, internalParent);

        final Term result = em.find(Term.class, term.getUri());
        assertThat(result.getParentTerms(), hasItem(new TermInfo(internalParent)));
        assertThat(result.getExternalParentTerms(), hasItem(new TermInfo(externalParent)));
    }

    @Test
    void setStateToDraftSetsTermStateAndUpdatesIt() {
        final Term term = generateTermWithId();
        term.setVocabulary(vocabulary.getUri());
        term.setVocabulary(vocabulary.getUri());
        transactional(() -> em.persist(term, descriptorFactory.termDescriptor(term)));
        final URI state = Generator.randomItem(Generator.TERM_STATES);
        sut.setState(term, state);

        final Term result = em.find(Term.class, term.getUri());
        assertNotNull(result);
        assertEquals(state, result.getState());
    }

    @Test
    void setStatusDoesUpdateInCorrectContext() {
        final Term term = generateTermWithId();
        term.setVocabulary(vocabulary.getUri());
        term.setVocabulary(vocabulary.getUri());
        transactional(() -> em.persist(term, descriptorFactory.termDescriptor(term)));
        final URI state = Generator.randomItem(Generator.TERM_STATES);
        sut.setState(term, state);

        transactional(() -> {
            final Repository repo = em.unwrap(Repository.class);
            try (final RepositoryConnection conn = repo.getConnection()) {
                final ValueFactory vf = conn.getValueFactory();
                assertTrue(conn.hasStatement(
                        vf.createIRI(term.getUri().toString()),
                        vf.createIRI(cz.cvut.kbss.termit.util.Vocabulary.s_p_has_state_of_term),
                        null,
                        false,
                        vf.createIRI(vocabulary.getUri().toString())));
                assertEquals(
                        1,
                        conn
                                .getStatements(
                                        vf.createIRI(term.getUri().toString()),
                                        vf.createIRI(cz.cvut.kbss.termit.util.Vocabulary.s_p_has_state_of_term),
                                        null)
                                .stream()
                                .count());
            }
        });
    }

    /** Bug kbss-cvut/termit-ui#282 */
    @Test
    void removingExactMatchFromInverseSideWorksInTransaction() {
        enableRdfsInference(em);
        final Term term = generateTermWithId();
        term.setVocabulary(vocabulary.getUri());
        term.setVocabulary(vocabulary.getUri());
        final Term exactMatch = generateTermWithId();
        exactMatch.setVocabulary(childVocabulary.getUri());
        exactMatch.setVocabulary(childVocabulary.getUri());
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(term));
            em.persist(exactMatch, descriptorFactory.termDescriptor(exactMatch));
        });
        transactional(() -> {
            term.addExactMatch(new TermInfo(exactMatch));
            em.merge(term, descriptorFactory.termDescriptor(term));
        });

        transactional(() -> {
            // This simulates what happens in TermService
            final Term original = sut.findRequired(exactMatch.getUri());
            assertFalse(original.getInverseExactMatchTerms().isEmpty());
            exactMatch.setExactMatchTerms(null);
            sut.update(exactMatch);
        });

        final Term resultExactMatch = em.find(Term.class, exactMatch.getUri());
        assertThat(resultExactMatch.getExactMatchTerms(), anyOf(nullValue(), emptyCollectionOf(TermInfo.class)));
        assertThat(resultExactMatch.getInverseExactMatchTerms(), anyOf(nullValue(), emptyCollectionOf(TermInfo.class)));
        final Term resultTerm = em.find(Term.class, term.getUri());
        assertThat(resultTerm.getExactMatchTerms(), anyOf(nullValue(), emptyCollectionOf(TermInfo.class)));
    }

    @Test
    void updatePrunesEmptyTranslationsInMultilingualAttributes() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> em.persist(term, descriptorFactory.termDescriptor(term)));
        term.getLabel().set(Environment.LANGUAGE, "update");
        term.getLabel().set("cs", "");
        final MultilingualString expected = new MultilingualString(term.getLabel());
        expected.remove("cs");
        transactional(() -> sut.update(term));

        final Term result = em.find(Term.class, term.getUri());
        assertEquals(expected, result.getLabel());
    }

    @Test
    void persistPreparationPrunesEmptyTranslationsInMultilingualAttributes() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        term.getDefinition().set(Environment.LANGUAGE, "   ");
        term.getDefinition().set("cs", "Test");
        final MultilingualString expected = new MultilingualString(term.getDefinition());
        expected.remove(Environment.LANGUAGE);

        sut.addRootTermToVocabulary(term, vocabulary);

        final Term result = em.find(Term.class, term.getUri());
        assertEquals(expected, result.getDefinition());
    }

    @Test
    void removeRemovesHasTopConceptReferenceToRemovedTerm() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        vocabulary.addRootTerm(term);
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(term));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
        });

        sut.remove(term);
        assertNull(em.find(Term.class, term.getUri()));
        assertFalse(em.createNativeQuery("ASK { ?glossary ?hasTopConcept ?term . }", Boolean.class)
                .setParameter("glossary", vocabulary)
                .setParameter("hasTopConcept", URI.create(SKOS.HAS_TOP_CONCEPT))
                .setParameter("term", term)
                .getSingleResult());
    }

    @Test
    void removeThrowsWhenTermIsReferencedByOtherTerm() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final Term other = Generator.generateTermWithId(vocabulary.getUri());
        other.addRelatedTerm(new TermInfo(term));

        transactional(() -> {
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            em.persist(term, descriptorFactory.termDescriptor(term));
            em.flush();
            em.clear();
            em.persist(other, descriptorFactory.termDescriptor(other));
        });

        final AssetRemovalException exception = assertThrows(AssetRemovalException.class, () -> sut.remove(term));
        assertEquals("error.term.remove.relationshipsExist", exception.getMessageId());
    }

    @Test
    void removeThrowsAssetRemovalExceptionWhenTermIsReferencedByConfirmedOccurrences() {
        enableRdfsInference(em);
        final Term toRemove = Generator.generateTermWithId(vocabulary.getUri());
        vocabulary.addRootTerm(toRemove);
        final Term referencing = Generator.generateTermWithId(vocabulary.getUri());
        vocabulary.addRootTerm(referencing);
        final TermOccurrence occ =
                new TermDefinitionalOccurrence(toRemove.getUri(), new DefinitionalOccurrenceTarget(referencing));
        occ.getTarget().setSelectors(Set.of(new TextPositionSelector(0, 10)));
        transactional(() -> {
            em.persist(toRemove, descriptorFactory.termDescriptor(toRemove));
            em.persist(referencing, descriptorFactory.termDescriptor(referencing));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            em.persist(occ);
            em.persist(occ.getTarget());
        });

        final AssetRemovalException ex = assertThrows(AssetRemovalException.class, () -> sut.remove(toRemove));
        assertEquals("error.term.remove.annotationsExist", ex.getMessageId());
    }

    @Test
    void removeRemoveTermWhenItsOccurrencesAreOnlySuggested() {
        enableRdfsInference(em);
        final Term toRemove = Generator.generateTermWithId(vocabulary.getUri());
        vocabulary.addRootTerm(toRemove);
        final Term referencing = Generator.generateTermWithId(vocabulary.getUri());
        vocabulary.addRootTerm(referencing);
        final TermOccurrence occ =
                new TermDefinitionalOccurrence(toRemove.getUri(), new DefinitionalOccurrenceTarget(referencing));
        occ.addType(cz.cvut.kbss.termit.util.Vocabulary.s_c_suggested_term_occurrence);
        occ.getTarget().setSelectors(Set.of(new TextPositionSelector(0, 10)));
        transactional(() -> {
            em.persist(toRemove, descriptorFactory.termDescriptor(toRemove));
            em.persist(referencing, descriptorFactory.termDescriptor(referencing));
            em.merge(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            em.persist(occ);
            em.persist(occ.getTarget());
        });

        transactional(() -> {
            assertDoesNotThrow(() -> sut.remove(toRemove));
            assertNotNull(
                    em.find(TermDefinitionalOccurrence.class, occ.getUri()),
                    "Occurrences must remain until the outer transaction commits");
        });
        assertNull(em.find(Term.class, toRemove.getUri()));
        assertNull(em.find(TermDefinitionalOccurrence.class, occ.getUri()));
    }

    @Test
    void findDetachedReturnsTermDetachedFromPersistenceContext() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> em.persist(term, descriptorFactory.termDescriptor(term)));

        transactional(() -> {
            final Optional<Term> result = sut.findDetached(term.getUri());
            assertTrue(result.isPresent());
            assertFalse(em.contains(result.get()));
        });
    }

    @Test
    void
            findRequiredWithPopulatedCustomAttributesLoadsTermAndReplacesTermReferencesWithTermInfoInstanceInUnmappedProperties() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final Term referenced = Generator.generateTermWithId(vocabulary.getUri());
        final CustomAttribute customAtt =
                new CustomAttribute(Generator.generateUri(), MultilingualString.create("Test att", "en"), null);
        customAtt.setDomain(URI.create(SKOS.CONCEPT));
        customAtt.setRange(URI.create(SKOS.CONCEPT));
        term.setProperties(Map.of(customAtt.getUri().toString(), Set.of(referenced.getUri())));
        transactional(() -> {
            em.persist(term, descriptorFactory.termDescriptor(term));
            em.persist(referenced, descriptorFactory.termDescriptor(referenced));
            em.persist(customAtt, new EntityDescriptor(URI.create(CustomAttribute.CONTEXT)));
        });

        final Term result = sut.findRequiredWithPopulatedCustomAttributes(term.getUri());
        assertNotNull(result);
        assertThat(result.getProperties(), hasKey(customAtt.getUri().toString()));
        assertEquals(
                Set.of(new TermInfo(referenced)),
                result.getProperties().get(customAtt.getUri().toString()));
    }

    @Test
    void findRequiredWithPopulatedCustomAttributesReturnsRegularTermWhenItHasNoCustomAttributeTermReferences() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        transactional(() -> em.persist(term, descriptorFactory.termDescriptor(term)));

        final Term result = sut.findRequiredWithPopulatedCustomAttributes(term.getUri());
        assertTrue(result.getProperties().isEmpty());
    }

    @Test
    void addRootTermToVocabularyThrowsWhenTermIdentifierIsOutsideOfVocabularyNamespace() {
        final Term term = Generator.generateTerm();
        term.setVocabulary(vocabulary.getUri());
        final URI uri = Generator.generateUri("http://example.com/different/namespace/");
        term.setUri(uri);

        ValidationException e =
                assertThrows(ValidationException.class, () -> sut.addRootTermToVocabulary(term, vocabulary));

        assertEquals("term.created.error.iriNotInVocabularyNamespace", e.getMessageId());
    }

    @Test
    void addChildTermThrowsWhenTermIdentifierIsOutsideOfVocabularyNamespace() {
        final Term parent = Generator.generateTermWithId(vocabulary.getUri());
        final Term term = Generator.generateTerm();
        term.setVocabulary(vocabulary.getUri());
        final URI uri = Generator.generateUri("http://example.com/different/namespace/");
        term.setUri(uri);

        ValidationException e = assertThrows(ValidationException.class, () -> sut.addChildTerm(term, parent));

        assertEquals("term.created.error.iriNotInVocabularyNamespace", e.getMessageId());
    }

    @Test
    void removePublishesBeforeTermRemovalEvent() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        sut.addRootTermToVocabulary(term, vocabulary);

        sut.remove(term);

        ArgumentCaptor<BeforeTermRemovedEvent> captor = ArgumentCaptor.captor();
        verify(applicationEventPublisher).publishEvent(captor.capture());
        final BeforeTermRemovedEvent event = captor.getValue();
        assertEquals(term, event.getRemovalParams().termToRemove());
    }

    @Test
    void removeWithParamsPublishesBeforeTermRemovalEvent() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        sut.addRootTermToVocabulary(term, vocabulary);

        final TermRemovalParams params = new TermRemovalParams(term, SubTermRemovalStrategy.RECONNECT, false, true);

        sut.remove(params);

        ArgumentCaptor<BeforeTermRemovedEvent> captor = ArgumentCaptor.captor();
        verify(applicationEventPublisher).publishEvent(captor.capture());
        final BeforeTermRemovedEvent event = captor.getValue();
        assertEquals(term, event.getRemovalParams().termToRemove());
    }

    @Test
    void removeTermWithoutParamsThrowsWhenTermIsMemberOfOrderedCollection() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final OrderedTermCollection orderedTermCollection =
                Generator.generateOrderedTermCollection(vocabulary, List.of(term));
        transactional(() -> {
            sut.addRootTermToVocabulary(term, vocabulary);
            em.persist(orderedTermCollection, descriptorFactory.vocabularyDescriptor(vocabulary));
        });

        assertThrows(AssetRemovalException.class, () -> sut.remove(term));
    }

    @Test
    void removeTermWithParamsDoesNotBreakOrderedCollectionMembersList() {
        enableRdfsInference(em);
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final OrderedTermCollection orderedTermCollection = Generator.generateOrderedTermCollection(vocabulary);
        final List<URI> expectedMembers = new ArrayList<>(orderedTermCollection.getMembers());
        orderedTermCollection.getMembers().add(2, term.getUri());
        transactional(() -> {
            sut.addRootTermToVocabulary(term, vocabulary);
            em.persist(orderedTermCollection, descriptorFactory.vocabularyDescriptor(vocabulary));
        });

        sut.remove(new TermRemovalParams(term, SubTermRemovalStrategy.FAIL, false, true));

        final OrderedTermCollection updated = readOnlyTransactional(() -> em.find(
                OrderedTermCollection.class,
                orderedTermCollection.getUri(),
                descriptorFactory.vocabularyDescriptor(vocabulary)));
        assertFalse(updated.getMembers().contains(term.getUri()));

        assertEquals(expectedMembers.size(), updated.getMembers().size());
        assertEquals(expectedMembers, updated.getMembers());
    }

    @Test
    void removeTermWithParamsDoesNotRemoveTermFromCollectionWhenRelationshipsShouldNotBeRemoved() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final OrderedTermCollection orderedTermCollection = Generator.generateOrderedTermCollection(vocabulary);
        orderedTermCollection.getMembers().add(2, term.getUri());

        final List<URI> expectedMembers = new ArrayList<>(orderedTermCollection.getMembers());
        transactional(() -> {
            sut.addRootTermToVocabulary(term, vocabulary);
            em.persist(orderedTermCollection, descriptorFactory.vocabularyDescriptor(vocabulary));
        });

        final AssetRemovalException e = assertThrows(
                AssetRemovalException.class,
                () -> sut.remove(new TermRemovalParams(term, SubTermRemovalStrategy.FAIL, false, false)));
        assertThat(e.getMessage(), containsStringIgnoringCase("references to this term exist"));

        final OrderedTermCollection updated = readOnlyTransactional(() -> em.find(
                OrderedTermCollection.class,
                orderedTermCollection.getUri(),
                descriptorFactory.vocabularyDescriptor(vocabulary)));
        assertTrue(updated.getMembers().contains(term.getUri()));

        assertEquals(expectedMembers.size(), updated.getMembers().size());
        assertEquals(expectedMembers, updated.getMembers());
    }

    @Test
    void removeTermWithParamsDoesNotRemoveTermFromCollectionWhenRemovalFails() {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        final Term child = Generator.generateTermWithId(vocabulary.getUri());
        final OrderedTermCollection orderedTermCollection = Generator.generateOrderedTermCollection(vocabulary);
        orderedTermCollection.getMembers().add(2, term.getUri());

        final List<URI> expectedMembers = new ArrayList<>(orderedTermCollection.getMembers());
        transactional(() -> {
            sut.addRootTermToVocabulary(term, vocabulary);
            em.persist(orderedTermCollection, descriptorFactory.vocabularyDescriptor(vocabulary));
        });
        transactional(() -> sut.addChildTerm(child, term));

        final AssetRemovalException e = assertThrows(
                AssetRemovalException.class,
                () -> sut.remove(new TermRemovalParams(term, SubTermRemovalStrategy.FAIL, false, true)));
        assertThat(e.getMessage(), containsStringIgnoringCase("it is a parent"));

        final OrderedTermCollection updated = readOnlyTransactional(() -> em.find(
                OrderedTermCollection.class,
                orderedTermCollection.getUri(),
                descriptorFactory.vocabularyDescriptor(vocabulary)));
        assertTrue(updated.getMembers().contains(term.getUri()));

        assertEquals(expectedMembers.size(), updated.getMembers().size());
        assertEquals(expectedMembers, updated.getMembers());
    }
}
