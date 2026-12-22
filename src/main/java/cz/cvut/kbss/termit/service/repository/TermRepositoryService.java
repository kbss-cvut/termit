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

import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.termit.dto.Snapshot;
import cz.cvut.kbss.termit.dto.TermInfo;
import cz.cvut.kbss.termit.dto.assignment.TermOccurrences;
import cz.cvut.kbss.termit.dto.listing.FlatTermDto;
import cz.cvut.kbss.termit.dto.listing.TermDto;
import cz.cvut.kbss.termit.event.BeforeTermRemovedEvent;
import cz.cvut.kbss.termit.exception.AssetRemovalException;
import cz.cvut.kbss.termit.exception.NotFoundException;
import cz.cvut.kbss.termit.exception.TermItException;
import cz.cvut.kbss.termit.exception.UnsupportedOperationException;
import cz.cvut.kbss.termit.exception.ValidationException;
import cz.cvut.kbss.termit.model.CustomAttribute;
import cz.cvut.kbss.termit.model.Term;
import cz.cvut.kbss.termit.model.TermInfoWithParents;
import cz.cvut.kbss.termit.model.Term_;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.persistence.dao.BaseAssetDao;
import cz.cvut.kbss.termit.persistence.dao.TermDao;
import cz.cvut.kbss.termit.persistence.namespace.VocabularyNamespaceResolver;
import cz.cvut.kbss.termit.service.IdentifierResolver;
import cz.cvut.kbss.termit.service.business.TermOccurrenceService;
import cz.cvut.kbss.termit.service.repository.removal.SubTermRemovalStrategy;
import cz.cvut.kbss.termit.service.repository.removal.TermRemovalParams;
import cz.cvut.kbss.termit.service.snapshot.SnapshotProvider;
import cz.cvut.kbss.termit.service.term.AssertedInferredValueDifferentiator;
import cz.cvut.kbss.termit.service.term.OrphanedInverseTermRelationshipRemover;
import cz.cvut.kbss.termit.util.Constants;
import cz.cvut.kbss.termit.util.Utils;
import org.eclipse.rdf4j.model.Statement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.Nonnull;
import jakarta.validation.Validator;

import java.net.URI;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toList;

@Service
public class TermRepositoryService extends BaseAssetRepositoryService<Term, TermDto> implements SnapshotProvider<Term> {

    private static final Logger LOG = LoggerFactory.getLogger(TermRepositoryService.class);
    private final IdentifierResolver idResolver;

    private final TermDao termDao;

    private final OrphanedInverseTermRelationshipRemover orphanedRelationshipRemover;

    private final VocabularyRepositoryService vocabularyService;

    private final VocabularyNamespaceResolver namespaceResolver;

    private final TermOccurrenceService termOccurrenceService;

    private final DataRepositoryService dataService;
    private final ApplicationEventPublisher applicationEventPublisher;

    public TermRepositoryService(
            Validator validator,
            IdentifierResolver idResolver,
            TermDao termDao,
            OrphanedInverseTermRelationshipRemover orphanedRelationshipRemover,
            TermOccurrenceService termOccurrenceService,
            VocabularyRepositoryService vocabularyService,
            VocabularyNamespaceResolver namespaceResolver,
            DataRepositoryService dataService,
            ApplicationEventPublisher applicationEventPublisher) {
        super(validator);
        this.idResolver = idResolver;
        this.termDao = termDao;
        this.orphanedRelationshipRemover = orphanedRelationshipRemover;
        this.vocabularyService = vocabularyService;
        this.termOccurrenceService = termOccurrenceService;
        this.namespaceResolver = namespaceResolver;
        this.dataService = dataService;
        this.applicationEventPublisher = applicationEventPublisher;
    }

    @Override
    protected BaseAssetDao<Term> getPrimaryDao() {
        return termDao;
    }

    @Override
    protected TermDto mapToDto(Term entity) {
        return new TermDto(entity);
    }

    @Override
    public void persist(@Nonnull Term instance) {
        throw new UnsupportedOperationException(
                "Persisting term by itself is not supported. It has to be connected to a vocabulary or a parent term.");
    }

    /**
     * Finds a term and populates custom attributes with term references.
     *
     * <p>This means values of custom attributes that reference other terms and are by default represented only by the
     * term identifier are replaced by {@link TermInfo} instances.
     *
     * @param id Term identifier
     * @return Matching term
     * @throws NotFoundException If no such term exists
     */
    @Transactional(readOnly = true)
    public Term findRequiredWithPopulatedCustomAttributes(@Nonnull URI id) {
        final Term result = findRequired(id);
        termDao.detach(result);
        final URI termTypeUri = Term_.entityClassIRI.toURI();
        final List<CustomAttribute> termCustomAtts =
                dataService.findCustomAttributesByDomainAndRange(termTypeUri, termTypeUri);
        assert result.getProperties() != null;
        termCustomAtts.stream()
                .filter(ca -> result.getProperties().containsKey(ca.getUri().toString()))
                .forEach(ca -> {
                    final Set<Object> values =
                            result.getProperties().get(ca.getUri().toString());
                    final Set<TermInfo> toAdd = new HashSet<>();
                    final Iterator<Object> it = values.iterator();
                    while (it.hasNext()) {
                        final Object ref = it.next();
                        if (ref instanceof URI refUri) {
                            termDao.findTermInfo(refUri).ifPresent(ti -> {
                                it.remove();
                                toAdd.add(ti);
                            });
                        }
                    }
                    values.addAll(toAdd);
                });
        return result;
    }

    /**
     * Gets referenes to the given term.
     *
     * @param term the term to which references should be found
     * @param pageable Page spec
     * @return Page of statements where the given term is object
     */
    @Transactional(readOnly = true)
    public Page<Statement> findReferences(@Nonnull Term term, @Nonnull Pageable pageable) {
        return termDao.findReferences(term, pageable);
    }

    @Override
    protected void preUpdate(@Nonnull Term instance) {
        if (instance.getPrimaryLanguage() == null) {
            instance.setPrimaryLanguage(vocabularyService.getPrimaryLanguage(instance.getVocabulary()));
        }
        super.preUpdate(instance);
        // Existence check is done as part of super.preUpdate
        final Optional<Term> originalOpt = termDao.find(instance.getUri());
        assert originalOpt.isPresent();
        final Term original = originalOpt.get();
        SnapshotProvider.verifySnapshotNotModified(original);
        termDao.detach(original);
        final AssertedInferredValueDifferentiator differentiator = new AssertedInferredValueDifferentiator();
        differentiator.differentiateRelatedTerms(instance, original);
        differentiator.differentiateRelatedMatchTerms(instance, original);
        differentiator.differentiateExactMatchTerms(instance, original);
        differentiator.differentiateSymmetricCustomAttributes(
                instance, original, dataService.findSymmetricCustomAttributes());
        orphanedRelationshipRemover.removeOrphanedInverseTermRelationships(instance, original);
        instance.splitExternalAndInternalParents();
        pruneAndNormalizeTranslations(instance);
    }

    private void pruneAndNormalizeTranslations(Term instance) {
        assert instance != null;
        Utils.pruneBlankTranslations(instance.getLabel());
        Utils.normalizeTranslations(instance.getLabel());
        Utils.pruneBlankTranslations(instance.getDefinition());
        Utils.normalizeTranslations(instance.getDefinition());
        Utils.pruneBlankTranslations(instance.getDescription());
        Utils.normalizeTranslations(instance.getDescription());
        Utils.emptyIfNull(instance.getAltLabels()).forEach(label -> {
            Utils.pruneBlankTranslations(label);
            Utils.normalizeTranslations(label);
        });
        Utils.emptyIfNull(instance.getHiddenLabels()).forEach(label -> {
            Utils.pruneBlankTranslations(label);
            Utils.normalizeTranslations(label);
        });
    }

    @Override
    protected void postUpdate(@Nonnull Term instance) {
        final Vocabulary vocabulary = vocabularyService.findRequired(instance.getVocabulary());
        if (instance.hasParentInSameVocabulary()) {
            vocabulary.removeRootTerm(instance);
        } else {
            vocabulary.addRootTerm(instance);
        }
    }

    @Transactional
    public void setState(Term term, URI state) {
        Objects.requireNonNull(term);
        Objects.requireNonNull(state);
        SnapshotProvider.verifySnapshotNotModified(term);
        termDao.setState(term, state);
    }

    @Transactional
    public void addRootTermToVocabulary(Term instance, Vocabulary vocabulary) {
        prepareTermForPersist(instance, vocabulary);
        instance.setVocabulary(vocabulary.getUri());
        instance.splitExternalAndInternalParents();

        assert !instance.hasParentInSameVocabulary();
        addTermAsRootToVocabulary(instance, vocabulary.getUri());
        termDao.persist(instance, vocabulary);
    }

    private void prepareTermForPersist(Term instance, Vocabulary vocabulary) {
        // A new term will be missing value for sparql attribute which is required for validation
        instance.setPrimaryLanguage(vocabulary.getPrimaryLanguage());
        validate(instance);

        if (instance.getUri() == null) {
            instance.setUri(generateIdentifier(vocabulary, instance.getLabel()));
        }
        verifyIdentifierUnique(instance);
        pruneAndNormalizeTranslations(instance);

        final String preferredNamespace = namespaceResolver.resolveNamespace(vocabulary.getUri());
        if (!instance.getUri().toString().startsWith(preferredNamespace)) {
            throw new ValidationException(
                            "Term identifier " + Utils.uriToString(instance.getUri())
                                    + " must be inside Vocabulary preferred namespace: '"
                                    + preferredNamespace + "'",
                            "term.created.error.iriNotInVocabularyNamespace")
                    .addParameter("namespace", preferredNamespace);
        }
    }

    /**
     * Generates an identifier for a term based on the vocabulary namespace and the specified term label.
     *
     * @param vocabulary Vocabulary to which the term would belong
     * @param termLabel Label of the term
     * @return Term identifier
     */
    public URI generateIdentifier(Vocabulary vocabulary, MultilingualString termLabel) {
        Objects.requireNonNull(vocabulary);
        Objects.requireNonNull(termLabel);
        return idResolver.generateIdentifier(
                namespaceResolver.resolveNamespace(vocabulary.getUri()),
                termLabel.get(vocabulary.getPrimaryLanguage()));
    }

    private void addTermAsRootToVocabulary(Term instance, URI vocabularyIri) {
        // Load vocabulary so that it is managed and changes to it are persisted on commit
        final Vocabulary toUpdate = vocabularyService.findRequired(vocabularyIri);
        instance.setVocabulary(toUpdate.getUri());
        toUpdate.addRootTerm(instance);
    }

    /**
     * Creates new term from the {@code instance} and sets its {@code parentTerm}
     *
     * @param instance a new Term to persist
     * @param parentTerm the parent term to set for the {@code instance}
     */
    @Transactional
    public void addChildTerm(Term instance, Term parentTerm) {
        Objects.requireNonNull(instance);
        Objects.requireNonNull(parentTerm);

        SnapshotProvider.verifySnapshotNotModified(parentTerm);
        final URI vocabularyIri =
                instance.getVocabulary() != null ? instance.getVocabulary() : parentTerm.getVocabulary();

        final Vocabulary vocabulary = vocabularyService.findRequired(vocabularyIri);
        prepareTermForPersist(instance, vocabulary);

        instance.setVocabulary(vocabulary.getUri());
        instance.addParentTerm(parentTerm);
        instance.splitExternalAndInternalParents();
        if (!instance.hasParentInSameVocabulary()) {
            addTermAsRootToVocabulary(instance, vocabularyIri);
        }

        termDao.persist(instance, vocabulary);
    }

    /**
     * Finds a term with the specified identifier and returns it detached from the current persistence context.
     *
     * @param id Term identifier
     * @return Optional term detached from persistence context
     */
    @Transactional(readOnly = true)
    public Optional<Term> findDetached(URI id) {
        return termDao.find(id).stream().peek(termDao::detach).findFirst();
    }

    @Transactional(readOnly = true)
    public TermInfo findRequiredTermInfo(URI id) {
        return termDao.findTermInfo(id).orElseThrow(() -> NotFoundException.create(TermInfo.class.getSimpleName(), id));
    }

    /**
     * Gets all terms from a vocabulary, regardless of their position in the term hierarchy.
     *
     * <p>This returns all terms contained in a vocabulary's glossary.
     *
     * @param vocabulary Vocabulary whose terms should be returned. A reference is sufficient
     * @param pageSpec Page specifying result number and position
     * @param sortLang Language by which the terms should be sorted.
     * @return List of term DTOs ordered by label
     * @see #findAllFull(Vocabulary)
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAll(Vocabulary vocabulary, Pageable pageSpec, String sortLang) {
        return termDao.findAll(vocabulary, pageSpec, sortLang);
    }

    /**
     * Gets all terms from vocabulary, regardless of their position in the term hierarchy and returns them in a flat
     * structure.
     *
     * <p>This returns all terms contained in vocabulary's glossary.
     *
     * @param vocabulary Vocabulary whose terms should be returned. A reference is sufficient
     * @param pageSpec Page specifying result number and position
     * @param sortLang Language by which the terms should be sorted.
     * @return List of term DTOs ordered by label in a flat structure
     */
    @Transactional(readOnly = true)
    public List<FlatTermDto> findAllFlat(Vocabulary vocabulary, Pageable pageSpec, String sortLang) {
        return termDao.findAllFlat(vocabulary, pageSpec, sortLang);
    }

    /**
     * Gets all terms from vocabulary, regardless of their position in the term hierarchy and returns them in a flat
     * structure.
     *
     * <p>This returns all terms contained in vocabulary's glossary.
     *
     * @param vocabulary Vocabulary whose terms should be returned. A reference is sufficient
     * @param pageSpec Page specifying result number and position
     * @param sortLang Language by which the terms should be sorted.
     * @param includeTerms Identifier of terms that should be additionally included in the result
     * @return List of term DTOs ordered by label in a flat structure
     * @see #findAllFlat(Vocabulary, Pageable, String)
     */
    @Transactional(readOnly = true)
    public List<FlatTermDto> findAllFlat(
            Vocabulary vocabulary, Pageable pageSpec, String sortLang, Collection<URI> includeTerms) {
        return termDao.findAllFlat(vocabulary, pageSpec, sortLang, includeTerms);
    }

    /**
     * Finds all terms in the specified vocabulary, regardless of their position in the term hierarchy. Filters terms
     * that have label and definition in the instance language.
     *
     * <p>Terms are loaded <b>without</b> their subterms.
     *
     * @param vocabulary Vocabulary whose terms to retrieve. A reference is sufficient
     * @return List of vocabulary term DTOs ordered by label
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAllWithDefinition(Vocabulary vocabulary) {
        return termDao.findAllWithDefinition(vocabulary);
    }

    /**
     * Gets all terms from the specified vocabulary, regardless of their position in the term hierarchy.
     *
     * <p>This returns the full versions of all terms (complete metadata) contained in vocabulary's glossary, and thus
     * its performance may be worse. If complete metadata is not required, use {@link #findAll(Vocabulary, Pageable,
     * String)}.
     *
     * @param vocabulary Vocabulary whose terms should be returned
     * @return List of full terms ordered by label
     * @see #findAll(Vocabulary, Pageable, String)
     */
    @Transactional(readOnly = true)
    public List<Term> findAllFull(Vocabulary vocabulary) {
        return findAllFull(vocabulary, Constants.DEFAULT_PAGE_SPEC, null);
    }

    /**
     * Gets a page of terms from the specified vocabulary, regardless of their position in the term hierarchy.
     *
     * <p>This returns the full versions of the terms (complete metadata) contained in vocabulary's glossary, and thus
     * its performance may be worse. If complete metadata is not required, use {@link #findAll(Vocabulary, Pageable,
     * String)}.
     *
     * @param vocabulary Vocabulary whose terms should be returned
     * @param pageSpec Page specifying result number and position
     * @param sortLang Language by which the terms should be sorted.
     * @return List of full terms ordered by label
     * @see #findAll(Vocabulary, Pageable, String)
     */
    @Transactional(readOnly = true)
    public List<Term> findAllFull(Vocabulary vocabulary, Pageable pageSpec, String sortLang) {
        return termDao.findAllFull(vocabulary, pageSpec, sortLang).stream()
                .map(this::postLoad)
                .collect(toList());
    }

    /**
     * Finds terms from the specified vocabulary whose label matches the specified search string.
     *
     * @param searchString Search string to filter terms by
     * @param vocabulary Vocabulary whose terms should be returned
     * @param pageSpec Page specifying result number and position
     * @return List of full terms ordered by label
     */
    @Transactional(readOnly = true)
    public List<Term> findAllFull(String searchString, Vocabulary vocabulary, Pageable pageSpec) {
        return termDao.findAllFull(searchString, vocabulary, pageSpec).stream()
                .map(this::postLoad)
                .collect(toList());
    }

    /**
     * Finds all root terms (terms without parent term) in the specified vocabulary.
     *
     * <p>Terms with a label in the instance language are prepended.
     *
     * @param vocabulary Vocabulary whose terms should be returned
     * @param pageSpec Page specifying result number and position
     * @param includeTerms Identifiers of terms which should be a part of the result. Optional
     * @return Matching root terms
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAllRoots(Vocabulary vocabulary, Pageable pageSpec, Collection<URI> includeTerms) {
        return termDao.findAllRoots(vocabulary, pageSpec, includeTerms);
    }

    /**
     * Finds all root terms (terms without parent term).
     *
     * <p>Terms with a label in the instance language are prepended.
     *
     * @param pageSpec Page specifying result number and position
     * @param includeTerms Identifiers of terms which should be a part of the result. Optional
     * @return Matching root terms
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAllRoots(Pageable pageSpec, Collection<URI> includeTerms) {
        return termDao.findAllRoots(pageSpec, includeTerms);
    }

    /**
     * Finds all root terms (terms without parent term) in the specified collection of vocabularies.
     *
     * <p>Terms with a label in the instance language are prepended.
     *
     * @param vocabularies Collection of vocabulary URIs whose terms should be returned
     * @param pageSpec Page specifying result number and position
     * @param includeTerms Identifiers of terms which should be a part of the result. Optional
     * @return Matching root terms
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAllRootsInVocabularies(
            Collection<URI> vocabularies, Pageable pageSpec, Collection<URI> includeTerms) {
        return termDao.findAllRootsInVocabularies(vocabularies, pageSpec, includeTerms);
    }

    /**
     * Finds all terms which match the specified search string in the specified vocabulary.
     *
     * @param searchString Search string
     * @param vocabulary Vocabulary whose terms should be returned
     * @param pageSpec Page specifying result number and position
     * @return Matching terms
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAll(String searchString, Vocabulary vocabulary, Pageable pageSpec) {
        return termDao.findAll(searchString, vocabulary, pageSpec);
    }

    /**
     * Finds all terms which match the specified search string in the specified vocabulary and returns them in a flat
     * structure.
     *
     * @param searchString Search string
     * @param vocabulary Vocabulary whose terms should be returned
     * @param pageSpec Page specifying result number and position
     * @return Matching terms in a flat structure
     */
    @Transactional(readOnly = true)
    public List<FlatTermDto> findAllFlat(String searchString, Vocabulary vocabulary, Pageable pageSpec) {
        return termDao.findAllFlat(searchString, vocabulary, pageSpec);
    }

    /**
     * Gets all terms with label matching the searchString
     *
     * @param searchString String to search by
     * @param pageSpec Page specifying result number and position
     * @return List of terms ordered by label
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAll(String searchString, Pageable pageSpec, Collection<URI> includeTerms) {
        if (searchString.isBlank()) {
            return termDao.findAll(pageSpec, includeTerms);
        }
        return termDao.findAll(searchString, pageSpec);
    }

    /**
     * Gets all terms regardless vocabulary and returns them in a flat structure.
     *
     * @param searchString String to search by
     * @param pageSpec Page specifying result number and position
     * @return List of terms ordered by label in a flat structure
     */
    @Transactional(readOnly = true)
    public List<FlatTermDto> findAllFlat(String searchString, Pageable pageSpec, Collection<URI> includeTerms) {
        if (searchString.isBlank()) {
            return termDao.findAllFlat(pageSpec, includeTerms);
        }
        return termDao.findAllFlat(searchString, pageSpec);
    }

    /**
     * Finds all terms contained in any of the specified vocabularies.
     *
     * <p>Note that this method returns terms with all their ancestors eagerly loaded. If only direct parent terms are
     * necessary, prefer {@link #findAllFlatInVocabularies(Collection, Pageable)}.
     *
     * @param vocabularies Identifiers of vocabularies whose terms should be returned
     * @param pageSpec Page specification
     * @return List of matching terms
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAllInVocabularies(Collection<URI> vocabularies, Pageable pageSpec) {
        return termDao.findAllInVocabularies(vocabularies, pageSpec);
    }

    /**
     * Finds all terms contained in any of the specified vocabularies and returns them as a flat list of DTOs.
     *
     * <p>Returns terms as a list of {@link FlatTermDto} instances, i.e., only referencing direct parent terms.
     *
     * @param vocabularies Identifiers of vocabularies whose terms should be returned
     * @param pageSpec Page specification
     * @return Flat list of matching terms
     */
    @Transactional(readOnly = true)
    public List<FlatTermDto> findAllFlatInVocabularies(Collection<URI> vocabularies, Pageable pageSpec) {
        return termDao.findAllFlatInVocabularies(vocabularies, pageSpec);
    }

    /**
     * Finds all terms contained in any of the specified vocabularies and returns them as a flat list of DTOs.
     *
     * <p>Returns terms as a list of {@link FlatTermDto} instances, i.e., only referencing direct parent terms.
     *
     * @param vocabularies Identifiers of vocabularies whose terms should be returned
     * @param pageSpec Page specification
     * @return Flat list of matching terms
     */
    @Transactional(readOnly = true)
    public List<FlatTermDto> findAllFlatInVocabularies(
            Collection<URI> vocabularies, Pageable pageSpec, Collection<URI> includeTerms) {
        return termDao.findAllFlatInVocabularies(vocabularies, pageSpec, includeTerms);
    }

    /**
     * Finds terms whose label contains the specified search string in any of the specified vocabularies.
     *
     * <p>Note that this method returns terms with all their ancestors eagerly loaded. If only direct parent terms are
     * necessary, prefer {@link #findAllFlatInVocabularies(String, Collection, Pageable)}.+
     *
     * @param searchString String to search term labels by
     * @param vocabularies Identifiers of vocabularies whose terms should be searched
     * @param pageSpec Page specification
     * @return List of matching terms
     */
    @Transactional(readOnly = true)
    public List<TermDto> findAllInVocabularies(String searchString, Collection<URI> vocabularies, Pageable pageSpec) {
        return termDao.findAllInVocabularies(searchString, vocabularies, pageSpec);
    }

    /**
     * Finds terms whose label contains the specified search string in any of the specified vocabularies and returns
     * them as a flat list of DTOs.
     *
     * @param searchString String to search term labels by
     * @param vocabularies Identifiers of vocabularies whose terms should be searched
     * @param pageSpec Page specification
     * @return Flat list of matching terms
     */
    @Transactional(readOnly = true)
    public List<FlatTermDto> findAllFlatInVocabularies(
            String searchString, Collection<URI> vocabularies, Pageable pageSpec) {
        return termDao.findAllFlatInVocabularies(searchString, vocabularies, pageSpec);
    }

    /**
     * Finds all terms that are subterms of the specified term.
     *
     * @param parent Parent term
     * @return List of subterms
     */
    @Transactional(readOnly = true)
    public List<TermDto> findSubTerms(Term parent) {
        return termDao.findSubTerms(parent);
    }

    /**
     * Checks whether a term with the specified label exists in vocabulary with the specified URI.
     *
     * @param label Label to check
     * @param vocabulary Vocabulary in which terms will be searched
     * @param language Language to check the existence in, optional. If not specified, any language is accepted
     * @return Whether term with {@code label} already exists in vocabulary
     */
    @Transactional(readOnly = true)
    public boolean existsInVocabulary(String label, Vocabulary vocabulary, String language) {
        return termDao.existsInVocabulary(label, vocabulary, language);
    }

    /**
     * Gets the identifier of a term with the specified label in vocabulary with the specified URI.
     *
     * <p>Note that this method uses case-insensitive comparison, so that two labels differing just in character case
     * are considered the same here.
     *
     * @param label Label to search by
     * @param vocabulary Vocabulary in which terms will be searched
     * @param language Language tag of the label, optional. If not specified, any language is accepted
     * @return Identifier of matching term wrapped in an {@code Optional}, empty {@code Optional} if there is no such
     *     term
     */
    @Transactional(readOnly = true)
    public Optional<URI> findIdentifierByLabel(String label, Vocabulary vocabulary, String language) {
        return termDao.findIdentifierByLabel(label, vocabulary, language);
    }

    /**
     * Gets the identifier of vocabulary to which a term with the specified id belongs.
     *
     * @param termId Term identifier
     * @return Vocabulary identifier wrapped in {@code Optional}
     */
    @Transactional(readOnly = true)
    public Optional<URI> findTermVocabulary(URI termId) {
        return termDao.findTermVocabulary(termId);
    }

    /**
     * Removes a term according to the specified removal parameters.
     *
     * @param removalParams Params describing how the term should be removed
     */
    @Transactional
    public void remove(TermRemovalParams removalParams) {
        Objects.requireNonNull(removalParams);
        Objects.requireNonNull(removalParams.termToRemove().getUri());

        // Refresh the instance from storage, then detach it before traversing term relationships.
        // JOPA cannot manage the same individual as both Term and TermInfo,
        // which would otherwise prevent loading a child whose parent is the term currently being removed.
        final URI termUri = removalParams.termToRemove().getUri();
        Term toRemove = findRequired(termUri);
        removalParams = removalParams.withTerm(toRemove);
        applicationEventPublisher.publishEvent(new BeforeTermRemovedEvent(this, removalParams));
        termDao.detach(toRemove);

        LOG.debug("Removing term <{}>", termUri);

        LOG.debug("Applying sub-terms removal strategy for term <{}>", termUri);
        removalParams.subTermsStrategy().apply(removalParams, this);

        termDao.flushAndClear();

        if (removalParams.removeRelationships()) {
            LOG.debug("Removing references to term <{}>", toRemove.getUri());
            termDao.removeReferencesTo(toRemove);
        }

        termDao.flushAndClear();
        validateRemoval(toRemove, removalParams.removeOccurrences());
        // occurrences will be cleared by #postRemove asynchronously

        forceRemove(toRemove);
        LOG.debug("Removed term <{}>", toRemove.getUri());
    }

    /**
     * Removes the specified term from the repository. The term must not have any children, no confirmed occurrence must
     * exist and there must be no references to the term. Occurrences are cleaned up asynchronously after the removal
     * transaction commits.
     *
     * @param instance The instance to remove
     * @see #remove(TermRemovalParams)
     * @see #forceRemove(Term)
     */
    @Override
    public void remove(Term instance) {
        applicationEventPublisher.publishEvent(new BeforeTermRemovedEvent(
                this, new TermRemovalParams(instance, SubTermRemovalStrategy.FAIL, false, false)));
        super.remove(instance);
    }

    /**
     * Finds all terms with the specified identifiers and returns them with all their ancestors loaded.
     *
     * @param uris Identifiers of terms to find
     * @return List of matching terms
     */
    @Transactional(readOnly = true)
    public List<Term> findAllFullByUris(Collection<URI> uris) {
        return termDao.findAllFullByUris(uris);
    }

    /**
     * Checks that a term can be removed.
     *
     * @param instance The instance to be removed, not {@code null}
     * @see #validateRemoval(Term, boolean)
     * @throws AssetRemovalException If the specified term cannot be removed
     */
    @Override
    protected void preRemove(@Nonnull Term instance) {
        super.preRemove(instance);
        validateRemoval(instance, false);
    }

    /**
     * Ensures that the term can be removed.
     *
     * <p>A term can be removed if:
     *
     * <ul>
     *   <li>It does not occur in any resource and is not assigned to any resource
     *   <li>It does not have any children
     *   <li>Is not related to any other term via SKOS mapping properties
     * </ul>
     *
     * @param instance Term whose removal is being validated
     * @param skipOccurrences Whether confirmed occurrences will be cleaned up and check for their existence should be
     *     skipped
     * @throws AssetRemovalException If a confirmed occurrence blocks removal, children remain, or incoming vocabulary
     *     references remain
     */
    private void validateRemoval(Term instance, boolean skipOccurrences) {
        // do not check for occurrence existence if they will be removed
        if (!skipOccurrences && termOccurrenceService.existsOf(instance, true)) {
            throw annotationsExistException(termOccurrenceService.getOccurrenceInfo(instance).stream()
                    .filter(o -> !o.isSuggested())
                    .toList());
        }
        final Set<TermInfo> subTerms = instance.getSubTerms();
        if ((subTerms != null) && !subTerms.isEmpty()) {
            throw hasSubTermsException(subTerms);
        }
        if (termDao.referencesToTermExist(instance)) {
            throw new AssetRemovalException(
                    "Cannot delete the term. References to this term exist!", "error.term.remove.relationshipsExist");
        }
    }

    private static TermItException annotationsExistException(List<TermOccurrences> ai) {
        final String resources =
                ai.stream().map(TermOccurrences::getResourceLabel).collect(joining(","));
        return new AssetRemovalException(
                        "Cannot delete the term. It is used for annotating resources: " + resources,
                        "error.term.remove.annotationsExist")
                .addParameter("resources", resources);
    }

    public static TermItException hasSubTermsException(Set<TermInfo> subTerms) {
        final String children =
                subTerms.stream().map(t -> t.getUri().toString()).collect(joining(","));
        return new AssetRemovalException(
                        "Cannot delete the term. It is a parent of other terms: " + children,
                        "error.term.remove.hasSubTerms")
                .addParameter("subTerms", children);
    }

    @Override
    protected void postRemove(@Nonnull Term instance) {
        super.postRemove(instance);
        if (!instance.hasParentInSameVocabulary()) {
            final Vocabulary v = vocabularyService.findRequired(instance.getVocabulary());
            v.removeRootTerm(instance);
        }
        instance.consolidateParents();
        termDao.evictFromCache(instance.getParentTerms());
    }

    /**
     * Forcefully removes the specified term instance.
     *
     * <p>Extreme caution should be exercised when using this method as it does not perform any checks before removing
     * the specified instance.
     *
     * @param instance Term to remove
     * @see #remove(TermRemovalParams)
     * @see #remove(Term)
     */
    @Transactional
    public void forceRemove(@Nonnull Term instance) {
        super.preRemove(instance);
        termDao.remove(instance);
        postRemove(instance);
    }

    @Override
    public List<Snapshot> findSnapshots(Term asset) {
        return termDao.findSnapshots(asset);
    }

    @Override
    public Optional<Term> findVersionValidAt(URI assetId, Instant at) {
        return termDao.findVersionValidAt(assetId, at);
    }

    @Transactional
    public Set<TermInfoWithParents> findWithAllAncestors(Set<URI> termUris) {
        return termDao.findWithAllAncestors(termUris);
    }
}
