package cz.cvut.kbss.termit.service.business;

import cz.cvut.kbss.termit.dto.SkosCollectionDto;
import cz.cvut.kbss.termit.dto.filter.ChangeRecordFilterDto;
import cz.cvut.kbss.termit.dto.mapper.DtoMapper;
import cz.cvut.kbss.termit.event.CollectionTypeUpdateEvent;
import cz.cvut.kbss.termit.exception.NotFoundException;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.model.changetracking.AbstractChangeRecord;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection;
import cz.cvut.kbss.termit.model.collection.SkosCollection;
import cz.cvut.kbss.termit.model.collection.TermCollection;
import cz.cvut.kbss.termit.model.util.HasIdentifier;
import cz.cvut.kbss.termit.service.changetracking.ChangeRecordProvider;
import cz.cvut.kbss.termit.service.repository.ChangeRecordService;
import cz.cvut.kbss.termit.service.repository.SkosCollectionRepositoryService;
import cz.cvut.kbss.termit.util.Utils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

@Service
public class SkosCollectionService implements ChangeRecordProvider<SkosCollection<?>> {
    private static final Logger LOG = LoggerFactory.getLogger(SkosCollectionService.class);

    private final SkosCollectionRepositoryService repositoryService;
    private final VocabularyService vocabularyService;
    private final DtoMapper dtoMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final ChangeRecordService changeRecordService;

    public SkosCollectionService(
            SkosCollectionRepositoryService repositoryService,
            VocabularyService vocabularyService,
            DtoMapper dtoMapper,
            ChangeRecordService changeRecordService,
            ApplicationEventPublisher eventPublisher) {
        this.repositoryService = repositoryService;
        this.vocabularyService = vocabularyService;
        this.dtoMapper = dtoMapper;
        this.changeRecordService = changeRecordService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public Page<SkosCollectionDto> findAll(String searchString, Pageable pageSpec) {
        return repositoryService.findAll(searchString, pageSpec);
    }

    @Transactional(readOnly = true)
    public Page<SkosCollectionDto> findAll(
            URI vocabularyUri, String searchString, String searchLanguage, Pageable pageSpec) {
        final Vocabulary vocabulary = vocabularyService.getReference(vocabularyUri);
        return repositoryService.findAll(vocabulary, searchString, searchLanguage, pageSpec);
    }

    @Transactional
    @PreAuthorize("@vocabularyAuthorizationService.canModify(#skosCollection.vocabulary)")
    public void update(SkosCollectionDto skosCollection) {
        final Vocabulary vocabulary = vocabularyService.getReference(skosCollection.getVocabulary());
        final SkosCollection<?> existing = repositoryService
                .find(skosCollection.getUri(), vocabulary)
                .orElseThrow(() -> notFound(skosCollection.getUri(), vocabulary.getUri()));
        if (existing.isOrdered() != skosCollection.isOrdered()) {
            convertCollectionTypeAndUpdate(skosCollection, existing, vocabulary);
        } else {
            dtoMapper.updateCollectionFromDto(skosCollection, existing);
            repositoryService.update(existing, vocabulary);
        }
        LOG.debug("Updated collection <{}>", skosCollection.getUri());
    }

    private void convertCollectionTypeAndUpdate(
            SkosCollectionDto modifiedCollection, SkosCollection<?> existing, Vocabulary vocabulary) {
        Objects.requireNonNull(modifiedCollection.getUri());
        Objects.requireNonNull(existing.getUri());
        Objects.requireNonNull(existing.getMembers());

        SkosCollection<?> converted;
        if (modifiedCollection.isOrdered()) {
            assert !existing.isOrdered();
            converted = new OrderedTermCollection();
            ((OrderedTermCollection) converted).setMembers(new ArrayList<>(existing.getMembers()));
            ((OrderedTermCollection) converted).getMembers().sort(Comparator.naturalOrder());
        } else {
            assert existing.isOrdered();
            converted = new TermCollection();
            ((TermCollection) converted).setMembers(new HashSet<>(existing.getMembers()));
        }
        dtoMapper.updateCollectionFromDto(modifiedCollection, existing);
        dtoMapper.updateCollectionFromDto(modifiedCollection, converted);
        converted.setVocabulary(existing.getVocabulary());
        converted.setPrimaryLanguage(existing.getPrimaryLanguage());
        converted.setUri(existing.getUri());
        eventPublisher.publishEvent(new CollectionTypeUpdateEvent(this, existing));
        repositoryService.replace(existing, converted, vocabulary);
    }

    @Transactional
    @PreAuthorize("@vocabularyAuthorizationService.canModify(#skosCollection.vocabulary)")
    public void persist(SkosCollection<?> skosCollection) {
        final Vocabulary vocabulary = vocabularyService.getReference(skosCollection.getVocabulary());
        final String lang = vocabularyService.getPrimaryLanguage(vocabulary.getUri());
        skosCollection.setPrimaryLanguage(lang);
        repositoryService.persist(skosCollection, vocabulary);
        LOG.debug("Created new collection <{}> in vocabulary <{}>", skosCollection.getUri(), vocabulary.getUri());
    }

    @Transactional(readOnly = true)
    public Page<HasIdentifier> findMembers(URI collectionUri, URI vocabularyUri, Pageable pageSpec) {
        final Vocabulary vocabulary = vocabularyService.getReference(vocabularyUri);
        return repositoryService.findMembers(collectionUri, vocabulary, pageSpec);
    }

    @PreAuthorize("@vocabularyAuthorizationService.canRead(#vocabularyUri)")
    @Transactional(readOnly = true)
    public SkosCollectionDto findRequiredDto(URI collectionUri, URI vocabularyUri) {
        return repositoryService
                .findDto(collectionUri)
                .filter(dto -> dto.getVocabulary().equals(vocabularyUri))
                .orElseThrow(() -> notFound(collectionUri, vocabularyUri));
    }

    @PostAuthorize("@vocabularyAuthorizationService.canRead(returnObject.vocabulary)")
    @Transactional(readOnly = true)
    public SkosCollectionDto findRequiredDto(URI collectionUri) {
        return repositoryService
                .findDto(collectionUri)
                .orElseThrow(() -> NotFoundException.create(SkosCollection.class, collectionUri));
    }

    @PreAuthorize("@vocabularyAuthorizationService.canModify(#vocabularyUri)")
    @Transactional
    public void remove(URI collectionUri, URI vocabularyUri) {
        final Vocabulary vocabulary = vocabularyService.getReference(vocabularyUri);
        final SkosCollection<?> collection = repositoryService
                .find(collectionUri, vocabulary)
                .orElseThrow(() -> notFound(collectionUri, vocabularyUri));
        repositoryService.remove(collection, vocabulary);
        LOG.debug("Removed collection <{}> from vocabulary <{}>", collectionUri, vocabulary.getUri());
    }

    private static NotFoundException notFound(URI collectionUri, URI vocabularyUri) {
        return new NotFoundException("Collection " + Utils.uriToString(collectionUri) + " not found in vocabulary "
                + Utils.uriToString(vocabularyUri));
    }

    @PreAuthorize("@vocabularyAuthorizationService.canModify(#vocabularyUri)")
    @Transactional
    public void updateOrderedMemberPosition(
            URI collectionUri, URI vocabularyUri, URI memberIri, int originalPos, int newPos) {
        final Vocabulary vocabulary = vocabularyService.getReference(vocabularyUri);
        final OrderedTermCollection collection = repositoryService
                .findOrdered(collectionUri, vocabulary)
                .orElseThrow(() -> notFound(collectionUri, vocabularyUri));
        repositoryService.updateMemberPosition(collection, vocabulary, memberIri, originalPos, newPos);
        // the update itself is fast, the transaction commit is what takes long
        LOG.debug("Updated position of member <{}> in collection <{}>", memberIri, collectionUri);
    }

    @PreAuthorize("@vocabularyAuthorizationService.canModify(#vocabularyUri)")
    @Transactional(readOnly = true)
    public Page<HasIdentifier> findNonMembers(
            URI collectionUri, URI vocabularyUri, String searchString, Pageable pageSpec) {
        final Vocabulary vocabulary = vocabularyService.getReference(vocabularyUri);
        return repositoryService.findNonMembers(collectionUri, vocabulary, searchString, pageSpec);
    }

    @PreAuthorize("@vocabularyAuthorizationService.canModify(#vocabularyUri)")
    @Transactional
    public void addMember(URI collectionUri, URI vocabularyUri, URI member) {
        final Vocabulary vocabulary = vocabularyService.getReference(vocabularyUri);
        final SkosCollection<?> collection = repositoryService
                .find(collectionUri, vocabulary)
                .orElseThrow(() -> notFound(collectionUri, vocabularyUri));
        repositoryService.addMember(collection, vocabulary, member);
        LOG.debug("Added member <{}> to collection <{}>", member, collectionUri);
    }

    @PreAuthorize("@vocabularyAuthorizationService.canModify(#vocabularyUri)")
    @Transactional
    public void removeMember(URI collectionUri, URI vocabularyUri, URI member) {
        final Vocabulary vocabulary = vocabularyService.getReference(vocabularyUri);
        final SkosCollection<?> collection = repositoryService
                .find(collectionUri, vocabulary)
                .orElseThrow(() -> notFound(collectionUri, vocabularyUri));
        repositoryService.removeMember(collection, vocabulary, member);
        LOG.debug("Removed member <{}> from collection <{}>", member, collectionUri);
    }

    /**
     * Gets change records of the specified collection filtered by {@link ChangeRecordFilterDto}.
     *
     * @param collection Collection to find change records for
     * @param filterDto Filter parameters
     * @return List of change records, ordered by record timestamp in descending order
     */
    @Override
    public List<AbstractChangeRecord> getChanges(SkosCollection<?> collection, ChangeRecordFilterDto filterDto) {
        return changeRecordService.getChanges(collection, filterDto);
    }

    /**
     * Gets change records of the specified collection filtered by {@link ChangeRecordFilterDto}.
     *
     * @param collectionUri Collection identifier to find change records for
     * @param vocabularyUri Vocabulary identifier to which the collection belongs
     * @param filterDto Filter parameters
     * @return List of change records, ordered by record timestamp in descending order
     */
    public List<AbstractChangeRecord> getChanges(
            URI collectionUri, URI vocabularyUri, ChangeRecordFilterDto filterDto) {
        final Vocabulary vocabulary = vocabularyService.getReference(vocabularyUri);
        final SkosCollection<?> collection = repositoryService
                .find(collectionUri, vocabulary)
                .orElseThrow(() -> notFound(collectionUri, vocabularyUri));
        return getChanges(collection, filterDto);
    }
}
