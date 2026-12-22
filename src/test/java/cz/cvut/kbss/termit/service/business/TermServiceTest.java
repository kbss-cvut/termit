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
package cz.cvut.kbss.termit.service.business;

import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.termit.dto.FullTermDtoWithAncestors;
import cz.cvut.kbss.termit.dto.SkosCollectionDto;
import cz.cvut.kbss.termit.dto.TermBatchEditDto;
import cz.cvut.kbss.termit.dto.TermInfo;
import cz.cvut.kbss.termit.dto.assignment.TermOccurrences;
import cz.cvut.kbss.termit.dto.filter.ChangeRecordFilterDto;
import cz.cvut.kbss.termit.dto.listing.TermDto;
import cz.cvut.kbss.termit.dto.mapper.DtoMapper;
import cz.cvut.kbss.termit.dto.mapper.DtoMapperImpl;
import cz.cvut.kbss.termit.environment.Environment;
import cz.cvut.kbss.termit.environment.Generator;
import cz.cvut.kbss.termit.exception.InvalidTermStateException;
import cz.cvut.kbss.termit.exception.NotFoundException;
import cz.cvut.kbss.termit.exception.PersistenceException;
import cz.cvut.kbss.termit.model.RdfsResource;
import cz.cvut.kbss.termit.model.Term;
import cz.cvut.kbss.termit.model.TermInfoWithParents;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.model.assignment.FileOccurrenceTarget;
import cz.cvut.kbss.termit.model.assignment.TermDefinitionSource;
import cz.cvut.kbss.termit.model.comment.Comment;
import cz.cvut.kbss.termit.persistence.context.VocabularyContextMapper;
import cz.cvut.kbss.termit.service.business.util.TermSelectionParams;
import cz.cvut.kbss.termit.service.comment.CommentService;
import cz.cvut.kbss.termit.service.document.TextAnalysisService;
import cz.cvut.kbss.termit.service.export.ExportConfig;
import cz.cvut.kbss.termit.service.export.ExportFormat;
import cz.cvut.kbss.termit.service.export.ExportType;
import cz.cvut.kbss.termit.service.export.VocabularyExporters;
import cz.cvut.kbss.termit.service.language.LanguageService;
import cz.cvut.kbss.termit.service.repository.ChangeRecordService;
import cz.cvut.kbss.termit.service.repository.SkosCollectionRepositoryService;
import cz.cvut.kbss.termit.service.repository.TermRepositoryService;
import cz.cvut.kbss.termit.service.security.authorization.TermAuthorizationService;
import cz.cvut.kbss.termit.util.Configuration;
import cz.cvut.kbss.termit.util.Constants;
import cz.cvut.kbss.termit.util.TypeAwareByteArrayResource;
import cz.cvut.kbss.termit.util.TypeAwareResource;
import cz.cvut.kbss.termit.util.Utils;
import org.apache.commons.lang3.function.TriConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigInteger;
import java.net.URI;
import java.time.Instant;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static cz.cvut.kbss.termit.environment.Generator.generateTermWithId;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyCollection;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TermServiceTest {

    @Mock
    private VocabularyExporters exporters;

    @Mock
    private VocabularyService vocabularyService;

    @Mock
    private VocabularyContextMapper vocabularyContextMapper;

    @Mock
    private TermRepositoryService termRepositoryService;

    @Mock
    private TextAnalysisService textAnalysisService;

    @Mock
    private TermOccurrenceService termOccurrenceRepositoryService;

    @Mock
    private ChangeRecordService changeRecordService;

    @Mock
    private CommentService commentService;

    @Mock
    private LanguageService languageService;

    @Spy
    private Configuration configuration = new Configuration();

    @Spy
    private DtoMapper dtoMapper = new DtoMapperImpl();

    @Mock
    private TermAuthorizationService termAuthorizationService;

    @Mock
    private SkosCollectionRepositoryService collectionRepositoryService;

    @InjectMocks
    private TermService sut;

    private final Vocabulary vocabulary = Generator.generateVocabularyWithId();

    @BeforeEach
    void setUp() {
        dtoMapper.setConfig(configuration);
    }

    @Test
    void exportGlossaryGetsGlossaryExportForSpecifiedVocabularyFromExporters() {
        final TypeAwareByteArrayResource resource = new TypeAwareByteArrayResource(
                "test".getBytes(), ExportFormat.EXCEL.getMediaType(), ExportFormat.EXCEL.getFileExtension());
        final ExportConfig exportConfig = new ExportConfig(ExportType.SKOS, ExportFormat.EXCEL.getMediaType());
        when(exporters.exportGlossary(vocabulary, exportConfig)).thenReturn(Optional.of(resource));
        final Optional<TypeAwareResource> result = sut.exportGlossary(vocabulary, exportConfig);
        assertTrue(result.isPresent());
        assertEquals(resource, result.get());
        verify(exporters).exportGlossary(vocabulary, exportConfig);
    }

    @Test
    void findVocabularyLoadsVocabularyFromRepositoryService() {
        when(vocabularyService.findRequired(vocabulary.getUri())).thenReturn(vocabulary);
        final Vocabulary result = sut.findVocabularyRequired(vocabulary.getUri());
        assertEquals(vocabulary, result);
        verify(vocabularyService).findRequired(vocabulary.getUri());
    }

    @Test
    void findFindsTermByIdInRepositoryService() {
        final Term t = Generator.generateTermWithId();
        when(termRepositoryService.find(t.getUri())).thenReturn(Optional.of(t));
        final Optional<Term> result = sut.find(t.getUri());
        assertTrue(result.isPresent());
        assertEquals(t, result.get());
        verify(termRepositoryService).find(t.getUri());
    }

    @Test
    void findAllRootsWithPagingRetrievesRootTermsFromVocabularyUsingRepositoryService() {
        final List<TermDto> terms = Collections.singletonList(new TermDto(Generator.generateTermWithId()));
        when(termRepositoryService.findAllRoots(eq(vocabulary), eq(Constants.DEFAULT_PAGE_SPEC), anyCollection()))
                .thenReturn(terms);
        final List<TermDto> result = sut.findAllRoots(
                vocabulary,
                new TermSelectionParams(false, false, false, false, Constants.DEFAULT_PAGE_SPEC),
                Collections.emptyList());
        assertEquals(terms, result);
        verify(termRepositoryService).findAllRoots(vocabulary, Constants.DEFAULT_PAGE_SPEC, Collections.emptyList());
    }

    @Test
    void findAllRootsWithPagingRetrievesRootTermsUsingRepositoryService() {
        final List<TermDto> terms = Collections.singletonList(new TermDto(Generator.generateTermWithId()));
        when(termRepositoryService.findAllRoots(eq(Constants.DEFAULT_PAGE_SPEC), anyCollection()))
                .thenReturn(terms);
        final List<TermDto> result = sut.findAllRoots(Constants.DEFAULT_PAGE_SPEC, Collections.emptyList());
        assertEquals(terms, result);
        verify(termRepositoryService).findAllRoots(Constants.DEFAULT_PAGE_SPEC, Collections.emptyList());
    }

    @Test
    void getOccurrenceInfoRetrievesTermOccurrenceInfoFromRepositoryService() {
        final Term term = generateTermWithId();
        final List<TermOccurrences> occurrences = Collections.singletonList(new TermOccurrences(
                term.getUri(),
                Generator.generateUri(),
                "test",
                BigInteger.valueOf(125L),
                cz.cvut.kbss.termit.util.Vocabulary.s_c_file_term_occurrence,
                true));
        when(termOccurrenceRepositoryService.getOccurrenceInfo(term)).thenReturn(occurrences);
        final List<TermOccurrences> result = sut.getOccurrenceInfo(term);
        assertEquals(occurrences, result);
        verify(termOccurrenceRepositoryService).getOccurrenceInfo(term);
    }

    @Test
    void persistUsesRepositoryServiceToPersistTermIntoVocabulary() {
        final Term term = generateTermWithId();
        sut.persistRoot(term, vocabulary);
        verify(termRepositoryService).addRootTermToVocabulary(term, vocabulary);
    }

    @Test
    void persistUsesRepositoryServiceToPersistTermAsChildOfSpecifiedParentTerm() {
        final Term parent = generateTermWithId();
        final Term toPersist = generateTermWithId();
        sut.persistChild(toPersist, parent);
        verify(termRepositoryService).addChildTerm(toPersist, parent);
    }

    @Test
    void updateUsesRepositoryServiceToUpdateTerm() {
        final Term term = generateTermWithId();
        when(termRepositoryService.findRequired(term.getUri())).thenReturn(term);
        when(termRepositoryService.update(term)).thenReturn(term);
        sut.update(term);
        verify(termRepositoryService).update(term);
    }

    @Test
    void findSubTermsReturnsEmptyCollectionForTermWithoutSubTerms() {
        final Term term = generateTermWithId();
        when(termRepositoryService.findSubTerms(term)).thenReturn(List.of());
        final List<TermDto> result = sut.findSubTerms(term);
        assertTrue(result.isEmpty());
    }

    @Test
    void findSubTermsLoadsChildTermsOfTermUsingRepositoryService() {
        final Term parent = generateTermWithId();
        configuration.getPersistence().setLanguage("en");
        final List<TermDto> children = IntStream.range(0, 5)
                .mapToObj(i -> new TermDto(Generator.generateTermWithId()))
                .toList();
        when(termRepositoryService.findSubTerms(parent)).thenReturn(children);
        parent.setSubTerms(children.stream().map(TermInfo::new).collect(Collectors.toSet()));

        final List<TermDto> result = sut.findSubTerms(parent);
        assertEquals(children, result);
    }

    @Test
    void existsInVocabularyChecksForLabelExistenceInVocabularyViaRepositoryService() {
        final String label = "test";
        when(termRepositoryService.existsInVocabulary(label, vocabulary, Environment.LANGUAGE))
                .thenReturn(true);
        assertTrue(sut.existsInVocabulary(label, vocabulary, Environment.LANGUAGE));
        verify(termRepositoryService).existsInVocabulary(label, vocabulary, Environment.LANGUAGE);
    }

    @Test
    void findAllCallsFindAllInRepositoryService() {
        final List<TermDto> terms = Collections.singletonList(new TermDto(Generator.generateTermWithId()));
        final String searchString = "test";
        when(termRepositoryService.findAll(eq(searchString), any(Pageable.class), anyCollection()))
                .thenReturn(terms);
        final List<TermDto> result = sut.findAll(searchString, Constants.DEFAULT_PAGE_SPEC, Set.of());
        assertEquals(terms, result);
        verify(termRepositoryService).findAll(searchString, Constants.DEFAULT_PAGE_SPEC, Set.of());
    }

    @Test
    void getReferenceRetrievesTermReferenceFromRepositoryService() {
        final Term t = Generator.generateTermWithId();
        when(termRepositoryService.getReference(t.getUri())).thenReturn(t);
        final Term result = sut.getReference(t.getUri());
        assertEquals(t, result);
        verify(termRepositoryService).getReference(t.getUri());
    }

    @Test
    void findAllRootsWithIncludesRetrievesRootTermsUsingRepositoryService() {
        final List<TermDto> terms = Collections.singletonList(new TermDto(Generator.generateTermWithId()));

        final Vocabulary importedVocab = Generator.generateVocabularyWithId();
        final Vocabulary relatedVocab = Generator.generateVocabularyWithId();
        vocabulary.setRelatedVocabularies(Set.of(relatedVocab.getUri()));

        when(vocabularyService.getTransitivelyImportedVocabularies(vocabulary))
                .thenReturn(Collections.singleton(importedVocab.getUri()));

        when(termRepositoryService.findAllRootsInVocabularies(
                        anyCollection(), eq(Constants.DEFAULT_PAGE_SPEC), anyCollection()))
                .thenReturn(terms);

        final List<TermDto> result = sut.findAllRoots(
                vocabulary,
                new TermSelectionParams(false, false, true, true, Constants.DEFAULT_PAGE_SPEC),
                Collections.emptyList());

        assertEquals(terms, result);

        final Set<URI> expectedVocabularies =
                Set.of(vocabulary.getUri(), importedVocab.getUri(), relatedVocab.getUri());
        verify(termRepositoryService)
                .findAllRootsInVocabularies(expectedVocabularies, Constants.DEFAULT_PAGE_SPEC, Collections.emptyList());
    }

    @Test
    void removeRemovesTermViaRepositoryService() {
        final Term toRemove = generateTermWithId();
        sut.remove(toRemove);
        verify(termRepositoryService).remove(toRemove);
    }

    @Test
    void runTextAnalysisInvokesTextAnalysisOnSpecifiedTerm() {
        when(vocabularyService.getPrimaryLanguage(vocabulary.getUri())).thenReturn(vocabulary.getPrimaryLanguage());
        when(vocabularyContextMapper.getVocabularyContext(vocabulary.getUri())).thenReturn(vocabulary.getUri());
        final Term toAnalyze = generateTermWithId();
        when(termRepositoryService.findRequired(toAnalyze.getUri())).thenReturn(toAnalyze);
        sut.analyzeTermDefinition(toAnalyze, vocabulary.getUri());
        verify(textAnalysisService)
                .analyzeTermDefinition(toAnalyze, vocabulary.getUri(), vocabulary.getPrimaryLanguage());
    }

    @Test
    void persistChildInvokesTextAnalysisOnAllTermsInVocabulary() {
        final Term parent = generateTermWithId();
        parent.setVocabulary(vocabulary.getUri());
        final Term childToPersist = generateTermWithId();
        sut.persistChild(childToPersist, parent);
        verify(vocabularyService).runTextAnalysisOnAllTerms(vocabulary.getUri());
    }

    @Test
    void persistRootInvokesTextAnalysisOnAllTermsInVocabulary() {
        final Term toPersist = generateTermWithId();
        sut.persistRoot(toPersist, vocabulary);
        verify(vocabularyService).runTextAnalysisOnAllTerms(vocabulary.getUri());
    }

    @Test
    void updateInvokesTextAnalysisOnUpdatedTerm() {
        when(vocabularyService.getPrimaryLanguage(vocabulary.getUri())).thenReturn(vocabulary.getPrimaryLanguage());
        when(vocabularyContextMapper.getVocabularyContext(vocabulary.getUri())).thenReturn(vocabulary.getUri());
        final Term original = generateTermWithId(vocabulary.getUri());
        final Term toUpdate = new Term(original.getUri());
        toUpdate.setLabel(original.getLabel());
        final String newDefinition = "This term has acquired a new definition";
        toUpdate.setVocabulary(vocabulary.getUri());
        when(termRepositoryService.findRequired(toUpdate.getUri())).thenReturn(original);
        toUpdate.setDefinition(MultilingualString.create(newDefinition, Environment.LANGUAGE));
        when(termRepositoryService.update(toUpdate)).thenReturn(toUpdate);
        sut.update(toUpdate);
        verify(textAnalysisService)
                .analyzeTermDefinition(toUpdate, toUpdate.getVocabulary(), vocabulary.getPrimaryLanguage());
    }

    @Test
    void updateOfTermLabelInvokesTextAnalysisOnAllTermsInVocabulary() {
        final Term original = generateTermWithId(vocabulary.getUri());
        final Term toUpdate = new Term(original.getUri());
        toUpdate.setLabel(MultilingualString.create("new Label", Environment.LANGUAGE));
        final String newDefinition = "This term has acquired a new definition";
        toUpdate.setVocabulary(vocabulary.getUri());
        toUpdate.setDefinition(MultilingualString.create(newDefinition, Environment.LANGUAGE));
        when(termRepositoryService.findRequired(toUpdate.getUri())).thenReturn(original);
        when(termRepositoryService.update(toUpdate)).thenReturn(toUpdate);
        sut.update(toUpdate);
        verify(vocabularyService).runTextAnalysisOnAllTerms(vocabulary.getUri());
    }

    @Test
    void setTermDefinitionSourceSetsTermOnDefinitionAndPersistsIt() {
        final Term term = Generator.generateTermWithId();
        final TermDefinitionSource definitionSource = new TermDefinitionSource();
        definitionSource.setTarget(new FileOccurrenceTarget(Generator.generateFileWithId("test.html")));

        sut.setTermDefinitionSource(term, definitionSource);
        assertEquals(term.getUri(), definitionSource.getTerm());
        verify(termOccurrenceRepositoryService).persist(definitionSource);
    }

    @Test
    void setTermDefinitionReplacesExistingTermDefinition() {
        final Term term = Generator.generateTermWithId();
        final TermDefinitionSource existingSource = new TermDefinitionSource(
                term.getUri(), new FileOccurrenceTarget(Generator.generateFileWithId("existing.html")));
        term.setDefinitionSource(existingSource);
        final TermDefinitionSource definitionSource = new TermDefinitionSource();
        definitionSource.setTarget(new FileOccurrenceTarget(Generator.generateFileWithId("test.html")));

        sut.setTermDefinitionSource(term, definitionSource);
        assertEquals(term.getUri(), definitionSource.getTerm());
        verify(termOccurrenceRepositoryService).remove(existingSource.getUri());
        verify(termOccurrenceRepositoryService).persist(definitionSource);
    }

    @Test
    void getChangesRetrievesChangeRecordsFromChangeRecordService() {
        final Term asset = Generator.generateTermWithId();
        sut.getChanges(asset);
        verify(changeRecordService).getChanges(asset, new ChangeRecordFilterDto());
    }

    @Test
    void getCommentsRetrievesCommentsForSpecifiedTerm() {
        final Term term = Generator.generateTermWithId();
        final Comment comment = new Comment();
        comment.setAsset(term.getUri());
        comment.setCreated(Utils.timestamp());
        when(commentService.findAll(eq(term), any(Instant.class), any(Instant.class)))
                .thenReturn(Collections.singletonList(comment));

        final Instant from = Constants.EPOCH_TIMESTAMP;
        final Instant to = Utils.timestamp();
        final List<Comment> result = sut.getComments(term, from, to);
        assertEquals(Collections.singletonList(comment), result);
        verify(commentService).findAll(term, from, to);
    }

    @Test
    void addCommentAddsCommentToTermViaCommentService() {
        final Term term = Generator.generateTermWithId();
        final Comment comment = new Comment();
        comment.setContent("test comment");
        sut.addComment(comment, term);
        verify(commentService).addToAsset(comment, term);
    }

    @Test
    void getTermCountRetrievesTermCountFromVocabularyService() {
        final Integer count = 117;
        when(vocabularyService.getTermCount(any(Vocabulary.class))).thenReturn(count);
        final Vocabulary voc = new Vocabulary();
        voc.setUri(Generator.generateUri());
        final Integer result = sut.getTermCount(voc);
        assertEquals(count, result);
        verify(vocabularyService).getTermCount(voc);
    }

    @Test
    void persistRootInvokesTextAnalysisOnAllTermsInTargetVocabulary() {
        final Term term = generateTermWithId();

        sut.persistRoot(term, vocabulary);
        final InOrder inOrder = inOrder(termRepositoryService, vocabularyService);
        inOrder.verify(termRepositoryService).addRootTermToVocabulary(term, vocabulary);
        inOrder.verify(vocabularyService).runTextAnalysisOnAllTerms(vocabulary.getUri());
    }

    @Test
    void persistChildInvokesTextAnalysisOnAllTermsInParentTermVocabulary() {
        final Term parent = generateTermWithId();
        parent.setVocabulary(vocabulary.getUri());
        final Term childToPersist = generateTermWithId();

        sut.persistChild(childToPersist, parent);
        final InOrder inOrder = inOrder(termRepositoryService, vocabularyService);
        inOrder.verify(termRepositoryService).addChildTerm(childToPersist, parent);
        inOrder.verify(vocabularyService).runTextAnalysisOnAllTerms(vocabulary.getUri());
    }

    @Test
    void updateInvokesTextAnalysisOnAllTermsInTermsVocabularyWhenLabelHasChanged() {
        final Term original = generateTermWithId(vocabulary.getUri());
        final Term update = new Term(original.getUri());
        update.setLabel(new MultilingualString(original.getLabel()));
        update.setDefinition(new MultilingualString(original.getDefinition()));
        update.setDescription(new MultilingualString(original.getDescription()));
        update.setVocabulary(vocabulary.getUri());
        when(termRepositoryService.findRequired(original.getUri())).thenReturn(original);
        when(termRepositoryService.update(update)).thenReturn(update);
        update.getLabel().set(Environment.LANGUAGE, "updatedLabel");

        sut.update(update);
        verify(vocabularyService).runTextAnalysisOnAllTerms(vocabulary.getUri());
    }

    @Test
    void removeTermDefinitionSourceRemovesOccurrenceRepresentingSourceOfDefinitionOfSpecifiedTerm() {
        final Term term = generateTermWithId();
        final TermDefinitionSource defSource = new TermDefinitionSource(
                term.getUri(), new FileOccurrenceTarget(Generator.generateFileWithId("test.html")));
        defSource.setUri(Generator.generateUri());
        term.setDefinitionSource(defSource);

        sut.removeTermDefinitionSource(term);
        verify(termOccurrenceRepositoryService).remove(defSource.getUri());
    }

    @Test
    void removeTermDefinitionSourceDoesNothingWhenDoesNotHaveDefinitionSource() {
        final Term term = generateTermWithId();

        sut.removeTermDefinitionSource(term);
        verify(termOccurrenceRepositoryService, never()).remove(any());
    }

    @Test
    void setStateSetsStateViaRepositoryService() {
        final Term term = generateTermWithId();

        sut.setState(term, Generator.TERM_STATES[2]);
        verify(termRepositoryService).setState(term, Generator.TERM_STATES[2]);
    }

    @Test
    void setStateVerifiesThatStateExists() {
        final Term term = generateTermWithId();
        final URI state = Generator.randomItem(Generator.TERM_STATES);

        sut.setState(term, state);
        final InOrder inOrder = inOrder(languageService, termRepositoryService);
        inOrder.verify(languageService).verifyStateExists(state);
        inOrder.verify(termRepositoryService).setState(term, state);
    }

    @Test
    void setStateThrowsInvalidTermStateExceptionWhenAttemptingToSetTerminalStateToTermWhoseChildrenAreNotInTerminal() {
        final Term term = generateTermWithId();
        term.setSubTerms(Set.of(Generator.generateTermInfoWithId(), Generator.generateTermInfoWithId()));
        final List<RdfsResource> states = Stream.of(Generator.TERM_STATES)
                .map(uri -> new RdfsResource(
                        uri,
                        MultilingualString.create("State " + Generator.randomInt(0, 100), Environment.LANGUAGE),
                        null,
                        cz.cvut.kbss.termit.util.Vocabulary.s_c_term_state))
                .collect(Collectors.toList());
        final RdfsResource terminalState = states.get(states.size() - 1);
        terminalState.addType(cz.cvut.kbss.termit.util.Vocabulary.s_c_terminal_term_state);
        assertThat(term.getSubTerms().size(), lessThan(Generator.TERM_STATES.length));
        final Iterator<TermInfo> it = term.getSubTerms().iterator();
        int i = 0;
        while (it.hasNext()) {
            it.next().setState(Generator.TERM_STATES[i++]);
        }
        when(languageService.getTermStates()).thenReturn(states);
        assertThrows(InvalidTermStateException.class, () -> sut.setState(term, terminalState.getUri()));
        verify(termRepositoryService, never()).setState(eq(term), any(URI.class));
    }

    @Test
    void setStateThrowsInvalidTermStateExceptionWhenAttemptingToSetTerminalStateToTermWhoseChildrenHaveNoState() {
        final Term term = generateTermWithId();
        term.setSubTerms(Set.of(Generator.generateTermInfoWithId(), Generator.generateTermInfoWithId()));
        final List<RdfsResource> states = Stream.of(Generator.TERM_STATES)
                .map(uri -> new RdfsResource(
                        uri,
                        MultilingualString.create("State " + Generator.randomInt(0, 100), Environment.LANGUAGE),
                        null,
                        cz.cvut.kbss.termit.util.Vocabulary.s_c_term_state))
                .collect(Collectors.toList());
        final RdfsResource terminalState = states.get(states.size() - 1);
        terminalState.addType(cz.cvut.kbss.termit.util.Vocabulary.s_c_terminal_term_state);
        when(languageService.getTermStates()).thenReturn(states);
        assertThrows(InvalidTermStateException.class, () -> sut.setState(term, terminalState.getUri()));
        verify(termRepositoryService, never()).setState(eq(term), any(URI.class));
    }

    @Test
    void findConsolidatesTermRelationships() {
        final Term term = spy(generateTermWithId());
        when(termRepositoryService.find(term.getUri())).thenReturn(Optional.of(term));

        final Optional<Term> result = sut.find(term.getUri());
        assertTrue(result.isPresent());
        assertEquals(term, result.get());
        verify(term).consolidateInferred();
        verify(term).consolidateParents();
    }

    @Test
    void findConsolidatesParentTerms() {
        final Term term = generateTermWithId();
        when(termRepositoryService.find(term.getUri())).thenReturn(Optional.of(term));

        final Optional<Term> result = sut.find(term.getUri());
        assertTrue(result.isPresent());
        assertEquals(term, result.get());
    }

    @Test
    void findRequiredConsolidatesTermRelationships() {
        final Term term = spy(generateTermWithId());
        when(termRepositoryService.findRequired(term.getUri())).thenReturn(term);

        final Term result = sut.findRequired(term.getUri());
        assertEquals(term, result);
        verify(term).consolidateInferred();
        verify(term).consolidateParents();
    }

    @Test
    void findSnapshotsRetrievesTermSnapshotsFromRepositoryService() {
        final Term term = generateTermWithId();

        sut.findSnapshots(term);
        verify(termRepositoryService).findSnapshots(term);
    }

    @Test
    void findVersionValidAtRetrievesValidVersionFromRepositoryService() {
        final Term term = generateTermWithId();
        final Instant instant = Instant.now();
        when(termRepositoryService.findVersionValidAt(term.getUri(), instant)).thenReturn(Optional.of(term));

        sut.findVersionValidAt(term.getUri(), instant);
        verify(termRepositoryService).findVersionValidAt(term.getUri(), instant);
    }

    @Test
    void findVersionValidAtThrowsNotFoundExceptionWhenNoValidVersionExists() {
        final Term term = generateTermWithId();
        final Instant instant = Instant.now();
        when(termRepositoryService.findVersionValidAt(term.getUri(), instant)).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> sut.findVersionValidAt(term.getUri(), instant));
    }

    @Test
    void findVersionValidAtConsolidatesAttributeOnLoadedInstance() {
        final Term term = generateTermWithId();
        final Instant instant = Instant.now();
        final TermInfo related = Generator.generateTermInfoWithId();
        final TermInfo inverseRelated = Generator.generateTermInfoWithId();
        term.addRelatedTerm((related));
        term.setInverseRelated(Collections.singleton(inverseRelated));
        when(termRepositoryService.findVersionValidAt(term.getUri(), instant)).thenReturn(Optional.of(term));

        final Term result = sut.findVersionValidAt(term.getUri(), instant);
        assertThat(result.getRelated(), hasItems(related, inverseRelated));
    }

    @Test
    void updateVerifiesThatStateExistsTermState() {
        final Term original = generateTermWithId(vocabulary.getUri());
        when(termRepositoryService.findRequired(original.getUri())).thenReturn(original);
        final Term update = new Term(original.getUri());
        update.setLabel(new MultilingualString(original.getLabel()));
        update.setDefinition(new MultilingualString(original.getDefinition()));
        update.setDescription(new MultilingualString(original.getDescription()));
        update.setVocabulary(vocabulary.getUri());
        update.setState(Generator.randomItem(Generator.TERM_STATES));
        when(termRepositoryService.update(update)).thenReturn(update);
        sut.update(update);
        final InOrder inOrder = inOrder(languageService, termRepositoryService);
        inOrder.verify(languageService).verifyStateExists(update.getState());
        inOrder.verify(termRepositoryService).update(update);
    }

    @Test
    void batchEditUpdatesTermsWithNewProperties() {
        final Term term1 = Generator.generateTermWithId();
        final Term term2 = Generator.generateTermWithId();
        final TermBatchEditDto dto = new TermBatchEditDto();
        dto.setTargetTerms(Set.of(term1.getUri(), term2.getUri()));
        final String newType = "http://example.org/type";
        dto.setTypes(Set.of(newType));
        final TermInfo exactMatch = Generator.generateTermInfoWithId();
        dto.setExactMatchTerms(Set.of(exactMatch.getUri()));
        final TermInfo parent = Generator.generateTermInfoWithId();
        parent.setVocabulary(Generator.generateUri());
        dto.setParentTerms(Set.of(parent.getUri()));

        when(termRepositoryService.findRequired(term1.getUri())).thenReturn(term1);
        when(termRepositoryService.findRequired(term2.getUri())).thenReturn(term2);
        when(termRepositoryService.findRequiredTermInfo(exactMatch.getUri())).thenReturn(exactMatch);
        when(termRepositoryService.findRequiredTermInfo(parent.getUri())).thenReturn(parent);

        sut.batchEdit(vocabulary, dto);

        assertTrue(term1.getTypes().contains(newType));
        assertTrue(term1.getExactMatchTerms().contains(exactMatch));
        assertTrue(term1.hasParentInSameVocabulary()
                || (term1.getExternalParentTerms() != null
                        && !term1.getExternalParentTerms().isEmpty()));
        verify(termRepositoryService).update(term1);
        verify(termRepositoryService).update(term2);
    }

    @Test
    void batchEditDoesNotCallUpdateIfNoPropertiesChanged() {
        final Term term = Generator.generateTermWithId();
        final TermBatchEditDto dto = new TermBatchEditDto();
        dto.setTargetTerms(Set.of(term.getUri()));

        when(termRepositoryService.findRequired(term.getUri())).thenReturn(term);
        sut.batchEdit(vocabulary, dto);

        verify(termRepositoryService, never()).update(term);
    }

    @Test
    void persistRootSetsInitialStateOfPersistedInstance() {
        final Term toPersist = Generator.generateTerm();
        final RdfsResource initialState = new RdfsResource(
                Generator.TERM_STATES[0],
                MultilingualString.create("Initial", Environment.LANGUAGE),
                null,
                cz.cvut.kbss.termit.util.Vocabulary.s_c_initial_term_state);
        when(languageService.getInitialTermState()).thenReturn(Optional.of(initialState));

        sut.persistRoot(toPersist, vocabulary);
        verify(languageService).getInitialTermState();
        assertEquals(Generator.TERM_STATES[0], toPersist.getState());
    }

    @Test
    void persistChildSetsInitialStateOfPersistedInstance() {
        final Term parent = Generator.generateTermWithId(vocabulary.getUri());
        final Term toPersist = Generator.generateTerm();
        final RdfsResource initialState = new RdfsResource(
                Generator.TERM_STATES[0],
                MultilingualString.create("Initial", Environment.LANGUAGE),
                null,
                cz.cvut.kbss.termit.util.Vocabulary.s_c_initial_term_state);
        when(languageService.getInitialTermState()).thenReturn(Optional.of(initialState));

        sut.persistChild(toPersist, parent);
        verify(languageService).getInitialTermState();
        assertEquals(Generator.TERM_STATES[0], toPersist.getState());
    }

    @Test
    void updateThrowsInvalidTermStateExceptionWhenAttemptingToSetTerminalStateToTermWithNonTerminalChild() {
        final Term term = generateTermWithId();
        term.setSubTerms(Set.of(Generator.generateTermInfoWithId(), Generator.generateTermInfoWithId()));
        final List<RdfsResource> states = Stream.of(Generator.TERM_STATES)
                .map(uri -> new RdfsResource(
                        uri,
                        MultilingualString.create("State " + Generator.randomInt(0, 100), Environment.LANGUAGE),
                        null,
                        cz.cvut.kbss.termit.util.Vocabulary.s_c_term_state))
                .collect(Collectors.toList());
        final RdfsResource terminalState = states.get(states.size() - 1);
        terminalState.addType(cz.cvut.kbss.termit.util.Vocabulary.s_c_terminal_term_state);
        assertThat(term.getSubTerms().size(), lessThan(Generator.TERM_STATES.length));
        final Iterator<TermInfo> it = term.getSubTerms().iterator();
        int i = 0;
        while (it.hasNext()) {
            it.next().setState(Generator.TERM_STATES[i++]);
        }
        final Term original = new Term(term.getUri());
        original.setLabel(new MultilingualString(term.getLabel()));
        original.setDefinition(new MultilingualString(term.getDefinition()));
        original.setSubTerms(term.getSubTerms().stream().map(TermInfo::new).collect(Collectors.toSet()));
        term.setState(terminalState.getUri());

        when(languageService.getTermStates()).thenReturn(states);
        when(termRepositoryService.findRequired(term.getUri())).thenReturn(original);
        assertThrows(InvalidTermStateException.class, () -> sut.update(term));
        verify(termRepositoryService, never()).update(term);
    }

    @ParameterizedTest
    @MethodSource("findAllParams")
    void findAllInvokesCorrectRepositoryServiceMethodBasedOnParams(
            TermSelectionParams params, BiConsumer<TermRepositoryService, Vocabulary> verifier) {
        sut.findAll(vocabulary, params);
        verifier.accept(termRepositoryService, vocabulary);
    }

    @Test
    void findWithAllAncestorsReturnsTermsWithAncestorsResolvedByRepositoryService() {
        final TermInfoWithParents t1 = new TermInfoWithParents();
        final TermInfoWithParents t2 = new TermInfoWithParents();
        t1.setUri(Generator.generateUri());
        t2.setUri(Generator.generateUri());

        final Set<URI> termUris = Set.of(t1.getUri(), t2.getUri());
        when(termRepositoryService.findWithAllAncestors(termUris)).thenReturn(Set.of(t1, t2));

        final Set<TermInfoWithParents> result = sut.findWithAllAncestors(termUris);

        assertEquals(Set.of(t1, t2), result);
        verify(termRepositoryService).findWithAllAncestors(termUris);
    }

    @Test
    void findWithAllAncestorsThrowsPersistenceExceptionWhenRepositoryServiceDoesNotResolveAllRequestedTerms() {
        final TermInfoWithParents t1 = new TermInfoWithParents();
        t1.setUri(Generator.generateUri());

        final Set<URI> termUris = Set.of(t1.getUri(), Generator.generateUri());
        // Returning only one term and leaving other unresolved
        when(termRepositoryService.findWithAllAncestors(termUris)).thenReturn(Set.of(t1));

        assertThrows(PersistenceException.class, () -> sut.findWithAllAncestors(termUris));
    }

    @Test
    void findWithAllAncestorsReturnsEmptySetWhenNoTermUrisAreSpecified() {
        final Set<URI> termUris = Set.of();
        when(termRepositoryService.findWithAllAncestors(termUris)).thenReturn(Set.of());

        final Set<TermInfoWithParents> result = sut.findWithAllAncestors(termUris);

        assertTrue(result.isEmpty());
    }

    @Test
    void resolveAllAncestorsReturnsDtoWithEmptyAncestorsWhenTermHasNoAncestors() {
        final Term term = generateTermWithId(vocabulary.getUri());
        term.setParentTerms(Set.of());

        final FullTermDtoWithAncestors result = sut.resolveAllAncestors(term);

        assertEquals(term.getUri(), result.getUri());
        assertTrue(result.getAncestorTerms().isEmpty());
        verify(termRepositoryService).findWithAllAncestors(eq(Set.of()));
    }

    @Test
    void resolveAllAncestorsResolvesFullAncestorsChainUsingDirectAncestorIdentifiersOfTerm() {
        final Term term = generateTermWithId(vocabulary.getUri());
        final TermInfo directParentOne = Generator.generateTermInfoWithId();
        final TermInfo directParentTwo = Generator.generateTermInfoWithId();
        term.setParentTerms(Set.of(directParentOne, directParentTwo));
        final Set<URI> directParentIdentifiers = Set.of(directParentOne.getUri(), directParentTwo.getUri());

        final TermInfoWithParents resolvedParentOne = new TermInfoWithParents();
        resolvedParentOne.setUri(directParentOne.getUri());
        final TermInfoWithParents resolvedParentTwo = new TermInfoWithParents();
        resolvedParentTwo.setUri(directParentTwo.getUri());
        final Set<TermInfoWithParents> fullParents = Set.of(resolvedParentOne, resolvedParentTwo);
        when(termRepositoryService.findWithAllAncestors(directParentIdentifiers))
                .thenReturn(fullParents);

        final FullTermDtoWithAncestors result = sut.resolveAllAncestors(term);

        assertEquals(term.getUri(), result.getUri());
        assertEquals(fullParents, result.getAncestorTerms());
        verify(termRepositoryService).findWithAllAncestors(directParentIdentifiers);
        verify(dtoMapper).withAncestors(term, fullParents);
    }

    @Test
    void resolveAllAncestorsFiltersAncestorsWithTermAuthorizationService() {
        final Term term = Generator.generateTermWithId();
        final Set<TermInfo> parentTerms = Set.of();
        term.setParentTerms(parentTerms);

        sut.resolveAllAncestors(term);

        verify(termAuthorizationService).removeUnauthorizedTermsAndAncestors(notNull());
    }

    static Stream<Arguments> findAllParams() {
        return Stream.of(
                Arguments.of(new TermSelectionParams(false, false, false, false, PageRequest.of(5, 10)), (BiConsumer<
                                TermRepositoryService, Vocabulary>)
                        (repositoryService, vocabulary) ->
                                verify(repositoryService).findAll(vocabulary, PageRequest.of(5, 10), null)),
                Arguments.of(
                        new TermSelectionParams(true, false, false, false, Constants.DEFAULT_PAGE_SPEC),
                        (BiConsumer<TermRepositoryService, Vocabulary>)
                                (repositoryService, vocabulary) -> verify(repositoryService)
                                        .findAllFlat(vocabulary, Constants.DEFAULT_PAGE_SPEC, null, List.of())),
                Arguments.of(
                        new TermSelectionParams(false, true, false, false, Constants.DEFAULT_PAGE_SPEC),
                        (BiConsumer<TermRepositoryService, Vocabulary>) (repositoryService, vocabulary) ->
                                verify(repositoryService).findAllFull(vocabulary, Constants.DEFAULT_PAGE_SPEC, null)),
                Arguments.of(
                        new TermSelectionParams(true, false, true, false, Constants.DEFAULT_PAGE_SPEC),
                        (BiConsumer<TermRepositoryService, Vocabulary>)
                                (repositoryService, vocabulary) -> verify(repositoryService)
                                        .findAllFlatInVocabularies(
                                                anyCollection(), eq(Constants.DEFAULT_PAGE_SPEC), eq(List.of()))),
                Arguments.of(
                        new TermSelectionParams(false, false, false, true, Constants.DEFAULT_PAGE_SPEC),
                        (BiConsumer<TermRepositoryService, Vocabulary>)
                                (repositoryService, vocabulary) -> verify(repositoryService)
                                        .findAllInVocabularies(anyCollection(), eq(Constants.DEFAULT_PAGE_SPEC))),
                Arguments.of(
                        new TermSelectionParams(true, false, false, true, Constants.DEFAULT_PAGE_SPEC),
                        (BiConsumer<TermRepositoryService, Vocabulary>)
                                (repositoryService, vocabulary) -> verify(repositoryService)
                                        .findAllFlatInVocabularies(
                                                anyCollection(), eq(Constants.DEFAULT_PAGE_SPEC), eq(List.of()))));
    }

    @ParameterizedTest
    @MethodSource("findAllWithSearchStringParams")
    void findAllWithSearchStringInvokesCorrectRepositoryServiceMethodBasedOnParams(
            TermSelectionParams params, TriConsumer<TermRepositoryService, String, Vocabulary> verifier) {
        final String searchString = "test";
        sut.findAll(searchString, vocabulary, params);
        verifier.accept(termRepositoryService, searchString, vocabulary);
    }

    static Stream<Arguments> findAllWithSearchStringParams() {
        return Stream.of(
                Arguments.of(new TermSelectionParams(false, false, false, false, PageRequest.of(5, 10)), (TriConsumer<
                                TermRepositoryService, String, Vocabulary>)
                        (repositoryService, searchString, vocabulary) ->
                                verify(repositoryService).findAll(searchString, vocabulary, PageRequest.of(5, 10))),
                Arguments.of(
                        new TermSelectionParams(true, false, false, false, Constants.DEFAULT_PAGE_SPEC),
                        (TriConsumer<TermRepositoryService, String, Vocabulary>)
                                (repositoryService, searchString, vocabulary) -> verify(repositoryService)
                                        .findAllFlat(searchString, vocabulary, Constants.DEFAULT_PAGE_SPEC)),
                Arguments.of(
                        new TermSelectionParams(false, true, false, false, Constants.DEFAULT_PAGE_SPEC),
                        (TriConsumer<TermRepositoryService, String, Vocabulary>)
                                (repositoryService, searchString, vocabulary) -> verify(repositoryService)
                                        .findAllFull(searchString, vocabulary, Constants.DEFAULT_PAGE_SPEC)),
                Arguments.of(
                        new TermSelectionParams(true, false, true, false, Constants.DEFAULT_PAGE_SPEC),
                        (TriConsumer<TermRepositoryService, String, Vocabulary>)
                                (repositoryService, searchString, vocabulary) -> verify(repositoryService)
                                        .findAllFlatInVocabularies(
                                                eq(searchString), anyCollection(), eq(Constants.DEFAULT_PAGE_SPEC))),
                Arguments.of(
                        new TermSelectionParams(false, false, false, true, Constants.DEFAULT_PAGE_SPEC),
                        (TriConsumer<TermRepositoryService, String, Vocabulary>)
                                (repositoryService, searchString, vocabulary) -> verify(repositoryService)
                                        .findAllInVocabularies(
                                                eq(searchString), anyCollection(), eq(Constants.DEFAULT_PAGE_SPEC))),
                Arguments.of(
                        new TermSelectionParams(true, false, false, true, Constants.DEFAULT_PAGE_SPEC),
                        (TriConsumer<TermRepositoryService, String, Vocabulary>)
                                (repositoryService, searchString, vocabulary) -> verify(repositoryService)
                                        .findAllFlatInVocabularies(
                                                eq(searchString), anyCollection(), eq(Constants.DEFAULT_PAGE_SPEC))));
    }

    @Test
    void findAllCollectionsWithTermMapsPartialDtoToFullDtos() {
        final TermInfo info = Generator.generateTermInfoWithId();
        final List<SkosCollectionDto> partials = Stream.of(Generator.generateTermCollection(vocabulary))
                .map(dtoMapper::skosCollectionToDto)
                .toList();
        final List<SkosCollectionDto> fullDtos = Stream.of(Generator.generateTermCollection(vocabulary))
                .map(dtoMapper::skosCollectionToDto)
                .toList();
        when(collectionRepositoryService.findCollectionDtosWithMember(info.getUri()))
                .thenReturn(partials);
        when(collectionRepositoryService.findDto(any())).then(answer -> {
            URI uri = answer.getArgument(0);
            SkosCollectionDto partial = partials.stream()
                    .filter(dto -> dto.getUri().equals(uri))
                    .findAny()
                    .orElseThrow();
            int index = partials.indexOf(partial);
            return Optional.of(fullDtos.get(index));
        });

        final List<SkosCollectionDto> result = sut.findAllCollectionsWithTerm(info);
        assertEquals(fullDtos, result);
    }
}
