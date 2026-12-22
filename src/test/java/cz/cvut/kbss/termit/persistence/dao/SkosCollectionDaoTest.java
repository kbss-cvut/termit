package cz.cvut.kbss.termit.persistence.dao;

import cz.cvut.kbss.jopa.model.EntityManager;
import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.jopa.model.descriptors.Descriptor;
import cz.cvut.kbss.jopa.vocabulary.SKOS;
import cz.cvut.kbss.termit.dto.SkosCollectionDto;
import cz.cvut.kbss.termit.dto.TypeAwareEntity;
import cz.cvut.kbss.termit.environment.Environment;
import cz.cvut.kbss.termit.environment.Generator;
import cz.cvut.kbss.termit.model.Term;
import cz.cvut.kbss.termit.model.User;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection_;
import cz.cvut.kbss.termit.model.collection.SkosCollection;
import cz.cvut.kbss.termit.model.collection.SkosCollection_;
import cz.cvut.kbss.termit.model.collection.TermCollection;
import cz.cvut.kbss.termit.model.collection.TermCollection_;
import cz.cvut.kbss.termit.model.util.HasIdentifier;
import cz.cvut.kbss.termit.persistence.context.DescriptorFactory;
import cz.cvut.kbss.termit.persistence.snapshot.CascadingSnapshotCreator;
import cz.cvut.kbss.termit.util.Constants;
import cz.cvut.kbss.termit.util.Utils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Field;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkosCollectionDaoTest extends BaseDaoTestRunner {

    private static boolean modelLoaded = false;

    @Autowired
    private EntityManager em;

    @Autowired
    private SkosCollectionDao sut;

    @Autowired
    private VocabularyDao vocabularyDao;

    @Autowired
    private DescriptorFactory descriptorFactory;

    @Autowired
    private CascadingSnapshotCreator snapshotCreator;

    private Vocabulary vocabulary;
    private Descriptor vocabularyDescriptor;

    private List<Term> unorderedMembers;
    private TermCollection unorderedCollection;

    private List<Term> orderedMembers;
    private OrderedTermCollection orderedCollection;

    @BeforeEach
    void setUp() {
        if (!modelLoaded) {
            enableRdfsInference(em);
            modelLoaded = true;
        }
        vocabulary = Generator.generateVocabularyWithId();
        vocabularyDescriptor = descriptorFactory.vocabularyDescriptor(vocabulary);
        transactional(() -> vocabularyDao.persist(vocabulary));

        unorderedMembers = Generator.generateTermsWithIds(5);
        unorderedCollection = Generator.generateTermCollection(vocabulary, unorderedMembers);

        orderedMembers = Generator.generateTermsWithIds(5);
        orderedCollection = Generator.generateOrderedTermCollection(vocabulary, orderedMembers);

        transactional(() -> Stream.of(unorderedMembers, orderedMembers, Set.of(unorderedCollection, orderedCollection))
                .flatMap(Collection::stream)
                .forEach(e -> em.persist(e, vocabularyDescriptor)));
    }

    private static List<URI> identifiers(Collection<? extends HasIdentifier> collection) {
        return new ArrayList<>(collection.stream().map(HasIdentifier::getUri).toList());
    }

    /** Creates a term in the {@link #vocabulary} with the label in the vocabulary primary language. */
    private Term termWithLabel(String label) {
        return termWithLabel(vocabulary, label);
    }

    /** Creates a term in the {@link #vocabulary} with the specified label. */
    private Term termWithLabel(MultilingualString label) {
        return termWithLabel(vocabulary, label);
    }

    /** Creates a term in the vocabulary with the label in the vocabulary primary language. */
    private static Term termWithLabel(Vocabulary vocabulary, String label) {
        return termWithLabel(vocabulary, MultilingualString.create(label, vocabulary.getPrimaryLanguage()));
    }

    private static Term termWithLabel(Vocabulary vocabulary, MultilingualString label) {
        final Term term = Generator.generateTermWithId(vocabulary.getUri());
        term.setLabel(label);
        return term;
    }

    /** Creates terms in the vocabulary with the labels in the vocabulary primary language, in the order of labels. */
    private static List<Term> termsWithLabels(Vocabulary vocabulary, String... labels) {
        return Stream.of(labels).map(label -> termWithLabel(vocabulary, label)).toList();
    }

    /** Creates an empty collection in the vocabulary with the label in the vocabulary primary language. */
    private static TermCollection collectionWithLabel(Vocabulary vocabulary, String label) {
        return collectionWithLabel(vocabulary, MultilingualString.create(label, vocabulary.getPrimaryLanguage()));
    }

    private static TermCollection collectionWithLabel(Vocabulary vocabulary, MultilingualString label) {
        final TermCollection collection = Generator.generateTermCollection(vocabulary, List.of());
        collection.setLabel(label);
        return collection;
    }

    /** Persists the vocabulary along with the specified entities into the vocabulary context. */
    private void persistVocabulary(Vocabulary vocabulary, Collection<? extends HasIdentifier> entities) {
        final Descriptor descriptor = descriptorFactory.vocabularyDescriptor(vocabulary);
        transactional(() -> {
            vocabularyDao.persist(vocabulary);
            entities.forEach(e -> em.persist(e, descriptor));
        });
    }

    @Test
    void findAllReturnsAllCollectionsInVocabulary() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final TermCollection unrelated = Generator.generateTermCollection(anotherVocabulary);
        persistVocabulary(anotherVocabulary, List.of(unrelated));

        final List<SkosCollectionDto> result =
                sut.findAll(vocabulary, null, null, Pageable.ofSize(10)).getContent();

        assertEquals(2, result.size());
        final List<URI> identifiers = identifiers(result);
        assertTrue(identifiers.contains(unorderedCollection.getUri()));
        assertTrue(identifiers.contains(orderedCollection.getUri()));
    }

    @Test
    void findAllRespectsPagination() {
        final List<TermCollection> additional = Stream.generate(() -> Generator.generateTermCollection(vocabulary))
                .limit(3)
                .toList();

        transactional(() -> additional.forEach(c -> em.persist(c, vocabularyDescriptor)));

        final Set<URI> allCollections = new HashSet<>(identifiers(additional));
        allCollections.add(unorderedCollection.getUri());
        allCollections.add(orderedCollection.getUri());

        final Page<SkosCollectionDto> result = sut.findAll(vocabulary, null, null, PageRequest.of(1, 2));

        assertEquals(2, result.getSize());
        assertThat(result).map(SkosCollectionDto::getUri).isSubsetOf(allCollections);
        assertEquals(allCollections.size(), result.getTotalElements());
    }

    @Test
    void findAllReturnsDisjointPagesCoveringAllCollections() {
        final List<TermCollection> additional = Stream.generate(() -> Generator.generateTermCollection(vocabulary))
                .limit(3)
                .toList();
        transactional(() -> additional.forEach(c -> em.persist(c, vocabularyDescriptor)));

        final Set<URI> allCollections = new HashSet<>(identifiers(additional));
        allCollections.add(unorderedCollection.getUri());
        allCollections.add(orderedCollection.getUri());

        final int pageSize = 2;
        final List<URI> found = new ArrayList<>();
        for (int page = 0; page * pageSize < allCollections.size(); page++) {
            sut.findAll(vocabulary, null, null, PageRequest.of(page, pageSize)).forEach(dto -> found.add(dto.getUri()));
        }

        assertEquals(allCollections.size(), found.size());
        assertEquals(allCollections, new HashSet<>(found));
    }

    @Test
    void findAllReturnsEmptyListForPageBeyondLastCollection() {
        final Page<SkosCollectionDto> result = sut.findAll(vocabulary, null, null, PageRequest.of(1, 10));
        assertTrue(result.isEmpty());
    }

    private List<SkosCollectionDto> generateCollectionsWithLabelsAndFindAll(
            Pageable pageable, MultilingualString... labels) {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final List<TermCollection> collections = Stream.of(labels)
                .map(label -> collectionWithLabel(anotherVocabulary, label))
                .toList();
        persistVocabulary(anotherVocabulary, collections);
        return sut.findAll(anotherVocabulary, null, null, pageable).getContent();
    }

    private static List<String> labels(List<SkosCollectionDto> collections) {
        return collections.stream()
                .map(c -> c.getLabel().get(Environment.LANGUAGE))
                .toList();
    }

    @Test
    void findAllSortsCollectionsByLabelInVocabularyPrimaryLanguage() {
        final String otherLanguage = "cs";
        assertNotEquals(Environment.LANGUAGE, otherLanguage);

        // label in the primary language sorts the opposite way than the label in the other language
        final MultilingualString zulu = MultilingualString.create("Zulu", Environment.LANGUAGE);
        zulu.set(otherLanguage, "Alpha");
        final List<SkosCollectionDto> result = generateCollectionsWithLabelsAndFindAll(
                PageRequest.of(0, 10),
                MultilingualString.create("Delta", Environment.LANGUAGE),
                zulu,
                MultilingualString.create("alpha", Environment.LANGUAGE),
                MultilingualString.create("Čep", Environment.LANGUAGE),
                MultilingualString.create("Cep", Environment.LANGUAGE));

        assertEquals(List.of("alpha", "Cep", "Čep", "Delta", "Zulu"), labels(result));
    }

    @Test
    void findAllSortsCollectionsByLabelDescendingWhenRequested() {
        final List<SkosCollectionDto> result = generateCollectionsWithLabelsAndFindAll(
                PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "label")),
                MultilingualString.create("Beta", Environment.LANGUAGE),
                MultilingualString.create("Gamma", Environment.LANGUAGE),
                MultilingualString.create("Alpha", Environment.LANGUAGE));

        assertEquals(List.of("Gamma", "Beta", "Alpha"), labels(result));
    }

    @Test
    void findAllTotalCountExcludesCollectionsWithoutLabelInVocabularyPrimaryLanguage() {
        // collection is not allowed to have missing primary language,
        // but the test ensures the find and count method use the same query
        final String otherLanguage = "cs";
        assertNotEquals(Environment.LANGUAGE, otherLanguage);
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final TermCollection labelled = collectionWithLabel(anotherVocabulary, "Alpha");
        final TermCollection unlabelled =
                collectionWithLabel(anotherVocabulary, MultilingualString.create("Beta", otherLanguage));
        persistVocabulary(anotherVocabulary, List.of(labelled, unlabelled));

        // a full page forces the total count to be queried instead of being derived from the page content
        final Page<SkosCollectionDto> result = sut.findAll(anotherVocabulary, null, null, PageRequest.of(0, 1));

        assertEquals(List.of(labelled.getUri()), identifiers(result.getContent()));
        assertEquals(1, result.getTotalElements());
    }

    @Test
    void findAllReturnsOnlyCollectionsWithLabelInVocabularyPrimaryLanguageMatchingSearchString() {
        final String otherLanguage = "cs";
        assertNotEquals(Environment.LANGUAGE, otherLanguage);
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final TermCollection matchingAlpha = collectionWithLabel(anotherVocabulary, "Alpha match");
        final TermCollection matchingBeta = collectionWithLabel(anotherVocabulary, "Beta match");
        // label matches only in the other language
        final MultilingualString otherLanguageLabel = MultilingualString.create("Gamma", Environment.LANGUAGE);
        otherLanguageLabel.set(otherLanguage, "Gamma match");
        final TermCollection matchingInOtherLanguage = collectionWithLabel(anotherVocabulary, otherLanguageLabel);
        persistVocabulary(anotherVocabulary, List.of(matchingAlpha, matchingBeta, matchingInOtherLanguage));

        // a full page forces the total count to be queried instead of being derived from the page content
        final Page<SkosCollectionDto> result = sut.findAll(anotherVocabulary, "match", null, PageRequest.of(0, 2));

        assertEquals(
                Set.of(matchingAlpha.getUri(), matchingBeta.getUri()), new HashSet<>(identifiers(result.getContent())));
        assertEquals(2, result.getTotalElements());
    }

    @ParameterizedTest
    @NullAndEmptySource
    void findAllReturnsAllCollectionsInVocabularyForNullOrEmptySearchString(String searchString) {
        // a full page forces the total count to be queried instead of being derived from the page content
        final Page<SkosCollectionDto> result = sut.findAll(vocabulary, searchString, null, PageRequest.of(0, 2));

        assertEquals(
                Set.of(unorderedCollection.getUri(), orderedCollection.getUri()),
                new HashSet<>(identifiers(result.getContent())));
        assertEquals(2, result.getTotalElements());
    }

    // the repository is shared between tests, so global queries may return collections persisted by other tests

    @Test
    void findAllReturnsCollectionsAcrossVocabularies() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final TermCollection otherCollection = Generator.generateTermCollection(anotherVocabulary);
        persistVocabulary(anotherVocabulary, List.of(otherCollection));

        final List<SkosCollectionDto> result =
                sut.findAll(null, Constants.DEFAULT_PAGE_SPEC).getContent();

        assertThat(identifiers(result))
                .contains(unorderedCollection.getUri(), orderedCollection.getUri(), otherCollection.getUri());
    }

    @ParameterizedTest
    @NullAndEmptySource
    void findAllReturnsAllCollectionsForNullOrEmptySearchString(String searchString) {
        final Page<SkosCollectionDto> result = sut.findAll(searchString, Constants.DEFAULT_PAGE_SPEC);

        assertThat(identifiers(result.getContent())).contains(unorderedCollection.getUri(), orderedCollection.getUri());
        assertEquals(result.getContent().size(), result.getTotalElements());
    }

    @Test
    void findAllReturnsOnlyCollectionsWithLabelMatchingSearchStringRegardlessOfLanguage() {
        final String otherLanguage = "cs";
        assertNotEquals(Environment.LANGUAGE, otherLanguage);

        final TermCollection matching = collectionWithLabel(vocabulary, "needle match");
        final TermCollection matchingInOtherLanguage =
                collectionWithLabel(vocabulary, MultilingualString.create("needle in Czech", otherLanguage));
        // a term with a matching label is not a collection and must not be returned
        final Term matchingTerm = termWithLabel("needle term");
        transactional(() -> Stream.of(matching, matchingInOtherLanguage, matchingTerm)
                .forEach(e -> em.persist(e, vocabularyDescriptor)));

        // a full page forces the total count to be queried instead of being derived from the page content
        final Page<SkosCollectionDto> result = sut.findAll("needle", PageRequest.of(0, 1));

        assertThat(identifiers(result.getContent()))
                .isSubsetOf(matching.getUri(), matchingInOtherLanguage.getUri())
                .hasSize(1);
        assertEquals(2, result.getTotalElements());
    }

    @Test
    void findAllReturnsEmptyPageWhenNoCollectionMatchesSearchString() {
        final Page<SkosCollectionDto> result = sut.findAll("nonexistent", Constants.DEFAULT_PAGE_SPEC);

        assertTrue(result.isEmpty());
        assertEquals(0, result.getTotalElements());
    }

    @Test
    void findAllReturnsDisjointPagesCoveringAllCollectionsAcrossVocabularies() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final List<TermCollection> additional = Stream.generate(
                        () -> Generator.generateTermCollection(anotherVocabulary))
                .limit(3)
                .toList();
        persistVocabulary(anotherVocabulary, additional);

        final Set<URI> allCollections = new HashSet<>(
                identifiers(sut.findAll(null, Constants.DEFAULT_PAGE_SPEC).getContent()));

        final int pageSize = 2;
        final List<URI> found = new ArrayList<>();
        Page<SkosCollectionDto> page;
        int pageNumber = 0;
        do {
            page = sut.findAll(null, PageRequest.of(pageNumber++, pageSize));
            page.forEach(dto -> found.add(dto.getUri()));
        } while (page.hasNext());

        assertEquals(allCollections, new HashSet<>(found));
    }

    @Test
    void findAllDoesNotReturnCollectionSnapshots() {
        createVocabularySnapshot();
        final Set<URI> snapshots = new HashSet<>(em.createNativeQuery(
                        "SELECT ?s WHERE { ?s ?isVersionOf ?original . }", URI.class)
                .setParameter(
                        "isVersionOf", URI.create(cz.cvut.kbss.termit.util.Vocabulary.s_p_is_version_of_collection))
                .setParameter("original", unorderedCollection.getUri())
                .getResultList());
        assertFalse(snapshots.isEmpty());

        final List<SkosCollectionDto> result =
                sut.findAll(null, Constants.DEFAULT_PAGE_SPEC).getContent();

        assertThat(identifiers(result))
                .contains(unorderedCollection.getUri(), orderedCollection.getUri())
                .doesNotContainAnyElementsOf(snapshots);
    }

    @Test
    void findAllMatchesSearchStringInSearchLanguageAndFallsBackToPrimaryLanguageForCollectionsWithoutIt() {
        final String searchLanguage = "cs";
        assertNotEquals(Environment.LANGUAGE, searchLanguage);

        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();

        final MultilingualString matchingLabel = MultilingualString.create("Alpha", Environment.LANGUAGE);
        matchingLabel.set(searchLanguage, "Alfa match");
        final TermCollection matchingInSearchLanguage = collectionWithLabel(anotherVocabulary, matchingLabel);

        // no label in the search language, the primary language label is used instead
        final TermCollection matchingInPrimaryLanguage = collectionWithLabel(anotherVocabulary, "Beta match");

        // label in the search language is used even when the primary language label matches
        final MultilingualString notMatchingLabel = MultilingualString.create("Gamma match", Environment.LANGUAGE);
        notMatchingLabel.set(searchLanguage, "Gama");
        final TermCollection notMatchingInSearchLanguage = collectionWithLabel(anotherVocabulary, notMatchingLabel);

        final TermCollection notMatching = collectionWithLabel(anotherVocabulary, "Delta");
        persistVocabulary(
                anotherVocabulary,
                List.of(matchingInSearchLanguage, matchingInPrimaryLanguage, notMatchingInSearchLanguage, notMatching));

        // a full page forces the total count to be queried instead of being derived from the page content
        final Page<SkosCollectionDto> result =
                sut.findAll(anotherVocabulary, "match", searchLanguage, PageRequest.of(0, 2));

        assertThat(identifiers(result.getContent()))
                .containsOnly(matchingInSearchLanguage.getUri(), matchingInPrimaryLanguage.getUri());
        assertEquals(2, result.getTotalElements());
    }

    @Test
    void findAllSortsCollectionsWithLabelInSearchLanguageFirstAndThenByLabelInPrimaryLanguage() {
        final String searchLanguage = "cs";
        assertNotEquals(Environment.LANGUAGE, searchLanguage);

        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final TermCollection alpha = collectionWithLabel(anotherVocabulary, "Alpha");
        final TermCollection bravo = collectionWithLabel(anotherVocabulary, "Bravo");

        // labels in the search language sort the opposite way than the labels in the primary language
        final MultilingualString yankeeLabel = MultilingualString.create("Yankee", Environment.LANGUAGE);
        yankeeLabel.set(searchLanguage, "Zeta");
        final TermCollection yankee = collectionWithLabel(anotherVocabulary, yankeeLabel);

        final MultilingualString zuluLabel = MultilingualString.create("Zulu", Environment.LANGUAGE);
        zuluLabel.set(searchLanguage, "Alfa");
        final TermCollection zulu = collectionWithLabel(anotherVocabulary, zuluLabel);

        persistVocabulary(anotherVocabulary, List.of(alpha, zulu, bravo, yankee));

        final List<SkosCollectionDto> result = sut.findAll(
                        anotherVocabulary, null, searchLanguage, PageRequest.of(0, 10))
                .getContent();

        assertEquals(identifiers(List.of(yankee, zulu, alpha, bravo)), identifiers(result));
    }

    @Test
    void findDtoReturnsDtoOfOrderedCollection() {
        final SkosCollectionDto expectedDto = Environment.getDtoMapper().skosCollectionToOrderedDto(orderedCollection);

        final SkosCollectionDto result = sut.findDto(orderedCollection.getUri()).orElseThrow();
        assertEquals(expectedDto, result);
    }

    @Test
    void findDtoReturnsDtoOfUnorderedCollection() {
        final SkosCollectionDto expectedDto = Environment.getDtoMapper().skosCollectionToDto(unorderedCollection);

        final SkosCollectionDto result =
                sut.findDto(unorderedCollection.getUri()).orElseThrow();
        assertEquals(expectedDto, result);
    }

    @Test
    void findMembersReturnsListOfTypeAwareEntitiesWithLoadedTypes() {
        orderedCollection.getMembers().add(1, unorderedCollection.getUri());
        orderedCollection.getMembers().sort(Comparator.comparing(URI::toString));

        transactional(() -> {
            em.merge(orderedCollection, vocabularyDescriptor);
        });

        final List<TypeAwareEntity> result = sut.findMembers(orderedCollection, Pageable.ofSize(100));

        assertEquals(orderedCollection.getMembers().size(), result.size());
        final List<URI> resultIdentifiers = identifiers(result);
        resultIdentifiers.sort(Comparator.comparing(URI::toString));
        assertEquals(orderedCollection.getMembers(), resultIdentifiers);

        result.forEach(e -> {
            assertFalse(e.getTypes().isEmpty());
            if (e.getUri().equals(unorderedCollection.getUri())) {
                assertTrue(e.isCollection());
                assertFalse(e.isTerm());
            } else {
                assertThat(e.getUri()).isIn(orderedCollection.getMembers());
                assertTrue(e.isTerm());
                assertFalse(e.isCollection());
            }
        });
    }

    @Test
    void findMembersRespectsPagination() {
        final List<TypeAwareEntity> result = sut.findMembers(orderedCollection, PageRequest.of(1, 2));

        final Set<URI> expected = new HashSet<>(orderedCollection.getMembers().subList(2, 4));
        assertEquals(2, result.size());
        assertThat(identifiers(result)).containsAll(expected);
        result.forEach(e -> assertTrue(e.isTerm()));
    }

    @Test
    void findMembersReturnsRemainingMembersOnLastPartialPage() {
        final List<TypeAwareEntity> result = sut.findMembers(orderedCollection, PageRequest.of(2, 2));

        final List<URI> expected = orderedCollection.getMembers().subList(4, 5);
        assertEquals(expected, identifiers(result));
    }

    @Test
    void findMembersReturnsEmptyListForPageBeyondLastMember() {
        final List<TypeAwareEntity> result = sut.findMembers(orderedCollection, PageRequest.of(1, 10));

        assertTrue(result.isEmpty());
    }

    @Test
    void findMembersOfUnorderedCollectionReturnsDisjointPagesCoveringAllMembers() {
        final int pageSize = 2;
        final List<URI> found = new ArrayList<>();
        for (int page = 0; page * pageSize < unorderedMembers.size(); page++) {
            final TermCollection collection = sut.find(TermCollection.class, unorderedCollection.getUri(), vocabulary)
                    .orElseThrow();
            sut.findMembers(collection, PageRequest.of(page, pageSize)).forEach(e -> found.add(e.getUri()));
        }

        assertEquals(unorderedMembers.size(), found.size());
        assertThat(found).containsAll(unorderedCollection.getMembers());
    }

    private TermCollection persistUnorderedCollection(Collection<? extends HasIdentifier> members) {
        final TermCollection collection = Generator.generateTermCollection(vocabulary, List.of());
        members.forEach(m -> collection.addMember(m.getUri()));
        transactional(() -> {
            members.forEach(m -> em.persist(m, vocabularyDescriptor));
            em.persist(collection, vocabularyDescriptor);
        });
        return collection;
    }

    @Test
    void findMembersOfUnorderedCollectionSortsMembersByLabelAscendingByDefault() {
        final Term delta = termWithLabel("Delta");
        final Term alpha = termWithLabel("alpha");
        final Term ccep = termWithLabel("Čep");
        final Term cep = termWithLabel("Cep");
        final TermCollection bravo = collectionWithLabel(vocabulary, "Bravo");

        final TermCollection collection = persistUnorderedCollection(List.of(delta, alpha, ccep, bravo, cep));

        final List<TypeAwareEntity> result = sut.findMembers(collection, PageRequest.of(0, 10));

        assertEquals(identifiers(List.of(alpha, bravo, cep, ccep, delta)), identifiers(result));
    }

    @Test
    void findMembersOfUnorderedCollectionSortsMembersByLabelDescendingWhenRequested() {
        final Term alpha = termWithLabel("Alpha");
        final Term beta = termWithLabel("Beta");
        final Term gamma = termWithLabel("Gamma");
        final TermCollection collection = persistUnorderedCollection(List.of(beta, gamma, alpha));

        final List<TypeAwareEntity> result =
                sut.findMembers(collection, PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "label")));

        assertEquals(identifiers(List.of(gamma, beta, alpha)), identifiers(result));
    }

    @Test
    void findMembersOfUnorderedCollectionUsesLabelInPrimaryLanguageForSorting() {
        // the label in the primary language sorts the opposite way than the label in the other language
        final MultilingualString firstLabel = MultilingualString.create("Alpha", Environment.LANGUAGE);
        firstLabel.set("cs", "Zulu");
        final MultilingualString secondLabel = MultilingualString.create("Zulu", Environment.LANGUAGE);
        secondLabel.set("cs", "Alpha");
        final Term first = termWithLabel(firstLabel);
        final Term second = termWithLabel(secondLabel);
        final TermCollection collection = persistUnorderedCollection(List.of(second, first));

        final List<TypeAwareEntity> ascending = sut.findMembers(collection, PageRequest.of(0, 10));
        assertEquals(identifiers(List.of(first, second)), identifiers(ascending));

        final List<TypeAwareEntity> descending =
                sut.findMembers(collection, PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "label")));
        assertEquals(identifiers(List.of(second, first)), identifiers(descending));
    }

    @Test
    void findMembersOfUnorderedCollectionReturnsSortedPage() {
        final List<Term> terms = termsWithLabels(vocabulary, "Alpha", "Bravo", "Charlie", "Delta", "Echo");
        final TermCollection collection = persistUnorderedCollection(terms.reversed());

        final List<TypeAwareEntity> result = sut.findMembers(collection, PageRequest.of(1, 2));

        assertEquals(identifiers(terms.subList(2, 4)), identifiers(result));
    }

    @Test
    void unorderedCollectionHasNoAdditionalTypeWhenRetrievedFromRepository() {
        // the type of the entity itself is not included in types field

        final TermCollection collection = sut.find(TermCollection.class, unorderedCollection.getUri(), vocabulary)
                .orElseThrow();
        assertTrue(collection.getTypes().isEmpty());

        final SkosCollectionDto dto = sut.findDto(unorderedCollection.getUri()).orElseThrow();
        assertTrue(dto.getTypes().isEmpty());
    }

    @Test
    void findReturnsEmptyWhenCollectionBelongsToDifferentVocabulary() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        transactional(() -> vocabularyDao.persist(anotherVocabulary));

        assertTrue(sut.find(TermCollection.class, unorderedCollection.getUri(), anotherVocabulary)
                .isEmpty());
    }

    @Test
    void persistPersistsCollectionIntoVocabularyContext() {
        final TermCollection collection = Generator.generateTermCollection(vocabulary, unorderedMembers);

        transactional(() -> sut.persist(collection, vocabulary));

        assertTrue(em.createNativeQuery("ASK { GRAPH ?ctx { ?x a ?type ; ?hasMember ?member . } }", Boolean.class)
                .setParameter("ctx", vocabulary.getUri())
                .setParameter("x", collection.getUri())
                .setParameter("type", URI.create(SKOS.COLLECTION))
                .setParameter("hasMember", TermCollection_.membersPropertyIRI.toURI())
                .setParameter("member", unorderedMembers.getFirst().getUri())
                .getSingleResult());
    }

    @Test
    void updateMergesCollectionIntoVocabularyContext() {
        final String oldLabel = orderedCollection.getLabel().get(Environment.LANGUAGE);
        final String updatedLabel = "Updated label";
        orderedCollection.getLabel().set(Environment.LANGUAGE, updatedLabel);

        transactional(() -> sut.update(orderedCollection, vocabulary));

        // assert updated label in correct graph
        assertTrue(em.createNativeQuery("ASK { GRAPH ?ctx { ?x ?hasLabel ?label . } }", Boolean.class)
                .setParameter("ctx", vocabulary.getUri())
                .setParameter("x", orderedCollection.getUri())
                .setParameter("hasLabel", SkosCollection_.labelPropertyIRI.toURI())
                .setParameter("label", updatedLabel, Environment.LANGUAGE)
                .getSingleResult());

        // assert old label removed
        assertFalse(em.createNativeQuery("ASK { ?x ?hasLabel ?label . }", Boolean.class)
                .setParameter("x", orderedCollection.getUri())
                .setParameter("hasLabel", SkosCollection_.labelPropertyIRI.toURI())
                .setParameter("label", oldLabel, Environment.LANGUAGE)
                .getSingleResult());
    }

    @Test
    void existsReturnsTrueWhenUnorderedCollectionExists() {
        assertTrue(sut.exists(unorderedCollection.getUri()));
    }

    @Test
    void existsReturnsTrueWhenOrderedCollectionExists() {
        assertTrue(sut.exists(orderedCollection.getUri()));
    }

    @Test
    void existsReturnsFalseWhenCollectionDoesNotExist() {
        assertFalse(sut.exists(Generator.generateUri()));
    }

    @Test
    void updateUpdatesCollectionWithNewLabel() {
        final String updatedLabel = "Updated label";
        orderedCollection.getLabel().set(Environment.LANGUAGE, updatedLabel);

        transactional(() -> sut.update(orderedCollection, vocabulary));

        OrderedTermCollection updated = readOnlyTransactional(
                () -> sut.find(OrderedTermCollection.class, orderedCollection.getUri(), vocabulary)
                        .orElseThrow());
        assertEquals(updatedLabel, updated.getLabel().get(Environment.LANGUAGE));
    }

    @Test
    void updateUpdatesCollectionDtoWithNewLabel() {
        final String updatedLabel = "Updated label";
        orderedCollection.getLabel().set(Environment.LANGUAGE, updatedLabel);

        transactional(() -> sut.update(orderedCollection, vocabulary));

        SkosCollectionDto updated = readOnlyTransactional(
                () -> sut.findDto(orderedCollection.getUri()).orElseThrow());
        assertEquals(updatedLabel, updated.getLabel().get(Environment.LANGUAGE));
    }

    @Test
    void removeRemovesUnorderedCollectionFromVocabularyContext() {
        transactional(() -> {
            SkosCollection<?> collection = sut.find(TermCollection.class, unorderedCollection.getUri(), vocabulary)
                    .orElseThrow();
            sut.remove(collection, vocabulary);
        });

        assertFalse(sut.exists(unorderedCollection.getUri()));
        assertFalse(em.createNativeQuery("ASK { GRAPH ?ctx { ?x ?y ?z . } }", Boolean.class)
                .setParameter("ctx", vocabulary.getUri())
                .setParameter("x", unorderedCollection.getUri())
                .getSingleResult());
    }

    @Test
    void removeRemovesOrderedCollectionFromVocabularyContext() {
        transactional(() -> {
            SkosCollection<?> collection = sut.find(OrderedTermCollection.class, orderedCollection.getUri(), vocabulary)
                    .orElseThrow();
            sut.remove(collection, vocabulary);
        });

        assertFalse(sut.exists(orderedCollection.getUri()));
        assertFalse(em.createNativeQuery("ASK { GRAPH ?ctx { ?x ?y ?z . } }", Boolean.class)
                .setParameter("ctx", vocabulary.getUri())
                .setParameter("x", orderedCollection.getUri())
                .getSingleResult());
    }

    @Test
    void removeEvictsCollectionDtoFromCache() {
        // load the DTO into the cache
        final SkosCollectionDto cached = readOnlyTransactional(
                () -> sut.findDto(orderedCollection.getUri()).orElseThrow());
        assertEquals(orderedCollection.getUri(), cached.getUri());

        transactional(() -> {
            SkosCollection<?> collection = sut.find(OrderedTermCollection.class, orderedCollection.getUri(), vocabulary)
                    .orElseThrow();
            sut.remove(collection, vocabulary);
        });

        assertTrue(readOnlyTransactional(() -> sut.findDto(orderedCollection.getUri()))
                .isEmpty());
    }

    private Page<TypeAwareEntity> findNonMembers(
            SkosCollection<?> collection, Vocabulary vocabulary, Pageable pageable) {
        return findNonMembers(collection, vocabulary, null, pageable);
    }

    private Page<TypeAwareEntity> findNonMembers(
            SkosCollection<?> collection, Vocabulary vocabulary, String searchString, Pageable pageable) {
        return readOnlyTransactional(() -> sut.findNonMembers(collection.getUri(), vocabulary, searchString, pageable));
    }

    private List<URI> findAddMemberOptionIdentifiers(
            SkosCollection<?> collection, Vocabulary vocabulary, Pageable pageable) {
        return identifiers(findNonMembers(collection, vocabulary, pageable).getContent());
    }

    /** Members that are not contained in {@link #unorderedCollection} */
    private Set<URI> membersNotInUnorderedCollection() {
        final Set<URI> options = new HashSet<>(orderedCollection.getMembers());
        options.add(orderedCollection.getUri());
        return options;
    }

    /**
     * Persists the vocabulary with the specified entities and an empty collection into the vocabulary context.
     *
     * @return the empty collection
     */
    private TermCollection persistVocabularyWithEmptyCollection(
            Vocabulary vocabulary, Collection<? extends HasIdentifier> entities) {
        final TermCollection collection = Generator.generateTermCollection(vocabulary, List.of());
        persistVocabulary(
                vocabulary,
                Stream.concat(entities.stream(), Stream.of(collection)).toList());
        return collection;
    }

    @Test
    void findNonMembersReturnsTermsAndCollectionsFromTheSameVocabulary() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final List<Term> anotherTerms = termsWithLabels(anotherVocabulary, "Alpha", "Bravo", "Charlie");
        final TermCollection anotherCollection = collectionWithLabel(anotherVocabulary, "Delta");
        persistVocabulary(
                anotherVocabulary,
                Stream.concat(anotherTerms.stream(), Stream.of(anotherCollection))
                        .toList());

        final List<Term> additionalTerms = termsWithLabels(vocabulary, "Echo", "Foxtrot");
        transactional(() -> additionalTerms.forEach(t -> em.persist(t, vocabularyDescriptor)));

        final Page<TypeAwareEntity> result = findNonMembers(orderedCollection, vocabulary, Constants.DEFAULT_PAGE_SPEC);

        final List<URI> expectedAddableMembers = Stream.of(
                        Set.of(unorderedCollection.getUri()),
                        unorderedCollection.getMembers(),
                        identifiers(additionalTerms))
                .flatMap(Collection::stream)
                .toList();

        assertEquals(expectedAddableMembers.size(), result.getNumberOfElements());
        assertThat(identifiers(result.getContent())).isSubsetOf(expectedAddableMembers);
    }

    @Test
    void findNonMembersExcludesMembersOfUnorderedCollection() {
        final List<URI> result =
                findAddMemberOptionIdentifiers(unorderedCollection, vocabulary, Constants.DEFAULT_PAGE_SPEC);

        assertThat(result).doesNotContainAnyElementsOf(unorderedCollection.getMembers());
        assertTrue(result.containsAll(orderedCollection.getMembers()));
    }

    @Test
    void findNonMembersExcludesMembersOfOrderedCollection() {
        final List<URI> result =
                findAddMemberOptionIdentifiers(orderedCollection, vocabulary, Constants.DEFAULT_PAGE_SPEC);

        assertThat(result).doesNotContainAnyElementsOf(orderedCollection.getMembers());
        assertTrue(result.containsAll(unorderedCollection.getMembers()));
    }

    @Test
    void findNonMembersExcludesCollectionItself() {
        final List<URI> result =
                findAddMemberOptionIdentifiers(unorderedCollection, vocabulary, Constants.DEFAULT_PAGE_SPEC);

        assertThat(result).doesNotContain(unorderedCollection.getUri()).contains(orderedCollection.getUri());
    }

    @Test
    void findNonMembersExcludesCollectionAlreadyBeingMember() {
        final TermCollection nested = Generator.generateTermCollection(vocabulary, List.of());
        final TermCollection collection = persistUnorderedCollection(List.of(nested));

        final List<URI> result = findAddMemberOptionIdentifiers(collection, vocabulary, Constants.DEFAULT_PAGE_SPEC);

        assertThat(result)
                .doesNotContain(nested.getUri())
                .contains(unorderedCollection.getUri(), orderedCollection.getUri());
    }

    @Test
    void findNonMembersSortsTermsByLabelAscendingByDefault() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final List<Term> terms = termsWithLabels(anotherVocabulary, "Alpha", "Bravo", "Charlie", "Delta");
        final TermCollection collection = persistVocabularyWithEmptyCollection(anotherVocabulary, terms.reversed());

        final List<URI> result =
                findAddMemberOptionIdentifiers(collection, anotherVocabulary, Constants.DEFAULT_PAGE_SPEC);

        assertEquals(identifiers(terms), result);
    }

    @Test
    void findNonMembersSortsTermsByLabelDescendingWhenRequested() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final Term alpha = termWithLabel(anotherVocabulary, "Alpha");
        final Term bravo = termWithLabel(anotherVocabulary, "Bravo");
        final Term charlie = termWithLabel(anotherVocabulary, "Charlie");
        // would be the last one if it was not placed before terms
        final TermCollection alphaCollection = collectionWithLabel(anotherVocabulary, "Alpha");
        final TermCollection collection = persistVocabularyWithEmptyCollection(
                anotherVocabulary, List.of(alpha, bravo, alphaCollection, charlie));

        final List<URI> result = findAddMemberOptionIdentifiers(
                collection, anotherVocabulary, PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "label")));

        assertEquals(identifiers(List.of(alphaCollection, charlie, bravo, alpha)), result);
    }

    @Test
    void findNonMembersSortsCollectionsByLabel() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final Term alpha = termWithLabel(anotherVocabulary, "Alpha");
        final Term bravo = termWithLabel(anotherVocabulary, "Bravo");
        // collection labels sort after term labels
        final TermCollection yankee = collectionWithLabel(anotherVocabulary, "Yankee");
        final TermCollection zulu = collectionWithLabel(anotherVocabulary, "Zulu");
        final TermCollection collection =
                persistVocabularyWithEmptyCollection(anotherVocabulary, List.of(bravo, zulu, alpha, yankee));

        final List<URI> result =
                findAddMemberOptionIdentifiers(collection, anotherVocabulary, Constants.DEFAULT_PAGE_SPEC);

        assertEquals(identifiers(List.of(yankee, zulu, alpha, bravo)), result);
    }

    @Test
    void findNonMembersUsesLabelInVocabularyPrimaryLanguage() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final String primaryLanguage = anotherVocabulary.getPrimaryLanguage();
        final String otherLanguage = "cs";
        assertNotEquals(otherLanguage, primaryLanguage);

        // the label in the primary language sorts the opposite way than the label in the other language
        final MultilingualString firstLabel = MultilingualString.create("Alpha", primaryLanguage);
        firstLabel.set(otherLanguage, "Zulu");
        final MultilingualString secondLabel = MultilingualString.create("Zulu", primaryLanguage);
        secondLabel.set(otherLanguage, "Alpha");
        final Term first = termWithLabel(anotherVocabulary, firstLabel);
        final Term second = termWithLabel(anotherVocabulary, secondLabel);
        final TermCollection collection =
                persistVocabularyWithEmptyCollection(anotherVocabulary, List.of(second, first));

        final List<URI> result =
                findAddMemberOptionIdentifiers(collection, anotherVocabulary, Constants.DEFAULT_PAGE_SPEC);

        assertEquals(identifiers(List.of(first, second)), result);
    }

    @Test
    void findNonMembersReturnsEntitiesWithResolvedTypes() {
        final List<TypeAwareEntity> result = findNonMembers(
                        unorderedCollection, vocabulary, Constants.DEFAULT_PAGE_SPEC)
                .getContent();

        assertEquals(membersNotInUnorderedCollection(), new HashSet<>(identifiers(result)));
        result.forEach(e -> {
            if (e.getUri().equals(orderedCollection.getUri())) {
                assertTrue(e.isCollection());
                assertTrue(e.isOrderedCollection());
                assertFalse(e.isTerm());
            } else {
                assertTrue(e.isTerm());
                assertFalse(e.isCollection());
            }
        });
    }

    @Test
    void findNonMembersRespectsPagination() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final List<Term> terms = termsWithLabels(anotherVocabulary, "Alpha", "Bravo", "Charlie", "Delta", "Echo");
        final TermCollection collection = persistVocabularyWithEmptyCollection(anotherVocabulary, terms.reversed());

        final List<URI> result = findAddMemberOptionIdentifiers(collection, anotherVocabulary, PageRequest.of(1, 2));

        assertEquals(identifiers(terms.subList(2, 4)), result);
    }

    @Test
    void findNonMembersReturnsDisjointPagesCoveringAllOptions() {
        final Set<URI> options = membersNotInUnorderedCollection();

        final int pageSize = 4;
        final List<URI> found = new ArrayList<>();
        for (int page = 0; page * pageSize < options.size(); page++) {
            found.addAll(
                    findAddMemberOptionIdentifiers(unorderedCollection, vocabulary, PageRequest.of(page, pageSize)));
        }

        assertEquals(options.size(), found.size());
        assertThat(found).containsAll(options);
    }

    @Test
    void findNonMembersReturnsTotalCountOfAllOptions() {
        final int pageSize = 2;

        final Page<TypeAwareEntity> result =
                findNonMembers(unorderedCollection, vocabulary, PageRequest.ofSize(pageSize));

        assertEquals(pageSize, result.getNumberOfElements());
        assertEquals(membersNotInUnorderedCollection().size(), result.getTotalElements());
    }

    @Test
    void findNonMembersReturnsEmptyPageWhenAllEntitiesAreMembers() {
        unorderedCollection.getMembers().addAll(membersNotInUnorderedCollection());
        transactional(() -> sut.update(unorderedCollection, vocabulary));

        final Page<TypeAwareEntity> result =
                findNonMembers(unorderedCollection, vocabulary, Constants.DEFAULT_PAGE_SPEC);

        assertTrue(result.isEmpty());
        assertEquals(0, result.getTotalElements());
    }

    @Test
    void findNonMembersReturnsOnlyTermsAndCollectionsWithLabelContainingSearchString() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final List<Term> terms = termsWithLabels(anotherVocabulary, "Main street", "Side street", "Park");
        final TermCollection streetCollection = collectionWithLabel(anotherVocabulary, "Streets");
        final TermCollection parkCollection = collectionWithLabel(anotherVocabulary, "Parks");
        final TermCollection collection = persistVocabularyWithEmptyCollection(
                anotherVocabulary,
                Stream.concat(terms.stream(), Stream.of(streetCollection, parkCollection))
                        .toList());

        final Page<TypeAwareEntity> result =
                findNonMembers(collection, anotherVocabulary, "street", Constants.DEFAULT_PAGE_SPEC);

        assertEquals(
                identifiers(List.of(streetCollection, terms.get(0), terms.get(1))), identifiers(result.getContent()));
    }

    @Test
    void findNonMembersMatchesSearchStringIgnoringCase() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final List<Term> terms = termsWithLabels(anotherVocabulary, "Alpha", "ALPHABET", "Bravo");
        final TermCollection collection = persistVocabularyWithEmptyCollection(anotherVocabulary, terms);

        final Page<TypeAwareEntity> result =
                findNonMembers(collection, anotherVocabulary, "aLpHa", Constants.DEFAULT_PAGE_SPEC);

        // alpha and alphabet
        assertEquals(identifiers(terms.subList(0, 2)), identifiers(result.getContent()));
    }

    @Test
    void findNonMembersMatchesSearchStringOnlyInVocabularyPrimaryLanguageLabel() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final String primaryLanguage = anotherVocabulary.getPrimaryLanguage();
        final String otherLanguage = "cs";
        assertNotEquals(otherLanguage, primaryLanguage);

        final MultilingualString matchingLabel = MultilingualString.create("Street", primaryLanguage);
        matchingLabel.set(otherLanguage, "Ulice");
        final MultilingualString nonMatchingLabel = MultilingualString.create("Road", primaryLanguage);
        nonMatchingLabel.set(otherLanguage, "Street");
        final Term matching = termWithLabel(anotherVocabulary, matchingLabel);
        final Term nonMatching = termWithLabel(anotherVocabulary, nonMatchingLabel);
        final TermCollection collection =
                persistVocabularyWithEmptyCollection(anotherVocabulary, List.of(matching, nonMatching));

        final Page<TypeAwareEntity> result =
                findNonMembers(collection, anotherVocabulary, "street", Constants.DEFAULT_PAGE_SPEC);

        assertEquals(identifiers(List.of(matching)), identifiers(result.getContent()));
    }

    @Test
    void findNonMembersReturnsTotalCountOfOptionsMatchingSearchString() {
        final Vocabulary anotherVocabulary = Generator.generateVocabularyWithId();
        final List<Term> terms = termsWithLabels(anotherVocabulary, "Street 1", "Street 2", "Street 3", "Park");
        final TermCollection collection = persistVocabularyWithEmptyCollection(anotherVocabulary, terms);
        final int pageSize = 2;

        final Page<TypeAwareEntity> result =
                findNonMembers(collection, anotherVocabulary, "street", PageRequest.ofSize(pageSize));

        assertEquals(pageSize, result.getNumberOfElements());
        assertEquals(3, result.getTotalElements());
    }

    @Test
    void findNonMembersReturnsAllOptionsWhenSearchStringIsEmpty() {
        final Page<TypeAwareEntity> result =
                findNonMembers(unorderedCollection, vocabulary, "", Constants.DEFAULT_PAGE_SPEC);

        assertEquals(membersNotInUnorderedCollection(), new HashSet<>(identifiers(result.getContent())));
        assertEquals(membersNotInUnorderedCollection().size(), result.getTotalElements());
    }

    @Test
    void findNonMembersReturnsEmptyPageWhenNoLabelContainsSearchString() {
        final Page<TypeAwareEntity> result = findNonMembers(
                unorderedCollection, vocabulary, "no label contains this string", Constants.DEFAULT_PAGE_SPEC);

        assertTrue(result.isEmpty());
        assertEquals(0, result.getTotalElements());
    }

    private static <T extends SkosCollection<?>> void assertCollectionEquals(T expected, T actual) {
        assertEquals(expected.getUri(), actual.getUri());
        assertEquals(expected.getLabel(), actual.getLabel());
        assertEquals(expected.getDescription(), actual.getDescription());
        assertEquals(expected.getVocabulary(), actual.getVocabulary());
        assertEquals(expected.getMembers(), actual.getMembers());
        assertEquals(Utils.emptyIfNull(expected.getTypes()), Utils.emptyIfNull(actual.getTypes()));
    }

    @Test
    void unorderedCollectionCanBeLoadedWithoutEntityDescriptor() {
        final TermCollection result =
                readOnlyTransactional(() -> em.find(TermCollection.class, unorderedCollection.getUri()));
        assertCollectionEquals(unorderedCollection, result);
    }

    @Test
    void orderedCollectionCanBeLoadedWithoutEntityDescriptor() {
        final OrderedTermCollection result =
                readOnlyTransactional(() -> em.find(OrderedTermCollection.class, orderedCollection.getUri()));
        assertCollectionEquals(orderedCollection, result);
    }

    /** @see <a href="https://github.com/kbss-cvut/jopa/issues/502">JOPA GH-502</a> */
    @Test
    void orderedCollectionCanBeLoadedWithoutEntityDescriptorWhenMembersAreGraduallyAdded() {
        final List<Term> newMembers = Generator.generateTermsWithIds(5);
        newMembers.forEach(term -> {
            term.setVocabulary(vocabulary.getUri());
            orderedCollection.addMember(term.getUri());
            transactional(() -> {
                em.persist(term, descriptorFactory.termDescriptor(term));
                sut.update(orderedCollection, vocabulary);
            });
        });

        final OrderedTermCollection result =
                readOnlyTransactional(() -> em.find(OrderedTermCollection.class, orderedCollection.getUri()));
        assertThat(result.getMembers()).containsAll(identifiers(newMembers));
        assertCollectionEquals(orderedCollection, result);
    }

    @Test
    void findDtoDoesNotLoadMembersOfUnorderedCollection() {
        final SkosCollectionDto dto = sut.findDto(unorderedCollection.getUri()).orElseThrow();
        assertNull(dto.getProperties().get(SKOS.MEMBER));
        assertNull(dto.getProperties().get(SKOS.MEMBER_LIST));

        Field membersField = ReflectionUtils.findField(SkosCollectionDto.class, "members");
        assertNotNull(membersField);
        ReflectionUtils.makeAccessible(membersField);
        Object membersSet = ReflectionUtils.getField(membersField, dto);
        assertEquals(Collections.emptySet(), membersSet);
    }

    /** Creates a snapshot of the {@link #vocabulary}, including its terms and collections. */
    private void createVocabularySnapshot() {
        final User author = Generator.generateUserWithId();
        transactional(() -> em.persist(author));
        Environment.setCurrentUser(author);
        transactional(() -> snapshotCreator.createSnapshot(vocabulary));
    }

    private URI findSnapshotIdentifier(URI original, String isVersionOfProperty) {
        return em.createNativeQuery("SELECT ?snapshot WHERE { ?snapshot ?isVersionOf ?original . }", URI.class)
                .setParameter("isVersionOf", URI.create(isVersionOfProperty))
                .setParameter("original", original)
                .getSingleResult();
    }

    private void assertSnapshotOfCollectionIsFoundBySnapshotOfTerm(SkosCollection<?> collection, Term member) {
        createVocabularySnapshot();
        final URI termSnapshot =
                findSnapshotIdentifier(member.getUri(), cz.cvut.kbss.termit.util.Vocabulary.s_p_is_version_of_term);
        final URI collectionSnapshot = findSnapshotIdentifier(
                collection.getUri(), cz.cvut.kbss.termit.util.Vocabulary.s_p_is_version_of_collection);
        final URI vocabularySnapshot = findSnapshotIdentifier(
                vocabulary.getUri(), cz.cvut.kbss.termit.util.Vocabulary.s_p_is_version_of_vocabulary);

        final List<SkosCollectionDto> result = sut.findCollectionsWithMember(termSnapshot);

        assertEquals(List.of(collectionSnapshot), identifiers(result));
        final SkosCollectionDto resultDto = result.getFirst();
        assertEquals(vocabularySnapshot, resultDto.getVocabulary());
    }

    @Test
    void findCollectionsWithMemberFindsSnapshotOfUnorderedCollectionBySnapshotOfTerm() {
        final Term member = Generator.generateTermWithId(vocabulary.getUri());
        final TermCollection collection = persistUnorderedCollection(List.of(member));

        assertSnapshotOfCollectionIsFoundBySnapshotOfTerm(collection, member);
    }

    @Test
    void findCollectionsWithMemberFindsSnapshotOfOrderedCollectionBySnapshotOfTerm() {
        final Term member = Generator.generateTermWithId(vocabulary.getUri());
        final OrderedTermCollection collection = Generator.generateOrderedTermCollection(vocabulary, List.of(member));
        transactional(() -> {
            em.persist(member, vocabularyDescriptor);
            em.persist(collection, vocabularyDescriptor);
        });

        assertSnapshotOfCollectionIsFoundBySnapshotOfTerm(collection, member);
    }

    @Test
    void orderedCollectionDoesNotContainMembersInAdditionalProperties() {
        final OrderedTermCollection result = sut.find(
                        OrderedTermCollection.class, orderedCollection.getUri(), vocabulary)
                .orElseThrow();
        assertNotNull(result.getProperties());
        assertThat(result.getProperties()).doesNotContainKey(OrderedTermCollection_.membersPropertyIRI.toString());
    }

    @Test
    void unorderedCollectionDoesNotContainMembersInAdditionalProperties() {
        final TermCollection result = sut.find(TermCollection.class, unorderedCollection.getUri(), vocabulary)
                .orElseThrow();
        assertNotNull(result.getProperties());
        assertThat(result.getProperties()).doesNotContainKey(TermCollection_.membersPropertyIRI.toString());
    }
}
