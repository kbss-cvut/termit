package cz.cvut.kbss.termit.service.business;

import cz.cvut.kbss.jopa.model.EntityManager;
import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.jopa.vocabulary.DC;
import cz.cvut.kbss.termit.dto.SkosCollectionDto;
import cz.cvut.kbss.termit.dto.mapper.DtoMapper;
import cz.cvut.kbss.termit.environment.Environment;
import cz.cvut.kbss.termit.environment.Generator;
import cz.cvut.kbss.termit.exception.NotFoundException;
import cz.cvut.kbss.termit.exception.ValidationException;
import cz.cvut.kbss.termit.model.Term;
import cz.cvut.kbss.termit.model.User;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection_;
import cz.cvut.kbss.termit.model.collection.SkosCollection;
import cz.cvut.kbss.termit.model.collection.TermCollection;
import cz.cvut.kbss.termit.persistence.context.DescriptorFactory;
import cz.cvut.kbss.termit.service.BaseServiceTestRunner;
import cz.cvut.kbss.termit.service.repository.SkosCollectionRepositoryService;
import cz.cvut.kbss.termit.service.repository.TermRepositoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SkosCollectionServiceTest extends BaseServiceTestRunner {

    private static boolean modelLoaded = false;

    @Autowired
    private EntityManager em;

    @Autowired
    private SkosCollectionService sut;

    @Autowired
    private SkosCollectionRepositoryService repositoryService;

    @Autowired
    private DtoMapper dtoMapper;

    private Vocabulary vocabulary;

    private TermCollection collection;

    @Autowired
    private TermRepositoryService termRepositoryService;

    @Autowired
    private DescriptorFactory descriptorFactory;

    @BeforeEach
    void setUp() {
        if (!modelLoaded) {
            enableRdfsInference(em);
            modelLoaded = true;
        }
        vocabulary = Generator.generateVocabularyWithId();
        collection = Generator.generateTermCollection(vocabulary);
        collection.setMembers(new HashSet<>());
        collection.setVocabulary(vocabulary.getUri());
        collection.setPrimaryLanguage(vocabulary.getPrimaryLanguage());
        User user = Generator.generateUserWithId();
        Environment.setCurrentUser(user);
        transactional(() -> {
            em.persist(vocabulary, descriptorFactory.vocabularyDescriptor(vocabulary));
            em.persist(user);
            em.persist(collection, descriptorFactory.assetDescriptor(vocabulary.getUri()));
        });
    }

    @Test
    void findRequiredDtoThrowsNotFoundExceptionWhenCollectionDoesNotExist() {
        assertThrows(NotFoundException.class, () -> sut.findRequiredDto(Generator.generateUri(), vocabulary.getUri()));
    }

    @Test
    void findMembersThrowsNotFoundExceptionWhenCollectionDoesNotExist() {
        assertThrows(
                NotFoundException.class,
                () -> sut.findMembers(Generator.generateUri(), vocabulary.getUri(), Pageable.ofSize(10)));
    }

    @Test
    void findMembersThrowsNotFoundExceptionWhenVocabularyDoesNotExist() {
        assertThrows(
                NotFoundException.class,
                () -> sut.findMembers(collection.getUri(), Generator.generateUri(), Pageable.ofSize(10)));
    }

    @Test
    void updateOrderedMemberPositionThrowsNotFoundExceptionWhenCollectionDoesNotExist() {
        assertThrows(
                NotFoundException.class,
                () -> sut.updateOrderedMemberPosition(
                        Generator.generateUri(), vocabulary.getUri(), Generator.generateUri(), 0, 1));
    }

    @Test
    void removeThrowsNotFoundExceptionWhenCollectionDoesNotExist() {
        assertThrows(NotFoundException.class, () -> sut.remove(Generator.generateUri(), vocabulary.getUri()));
    }

    @Test
    void addMemberThrowsNotFoundExceptionWhenCollectionDoesNotExist() {
        assertThrows(
                NotFoundException.class,
                () -> sut.addMember(Generator.generateUri(), vocabulary.getUri(), Generator.generateUri()));
    }

    @Test
    void addMemberThrowsNotFoundExceptionWhenMemberDoesNotExist() {
        final URI missingMember = Generator.generateUri();

        final NotFoundException ex = assertThrows(
                NotFoundException.class, () -> sut.addMember(collection.getUri(), vocabulary.getUri(), missingMember));
        assertThat(ex.getMessage()).contains(missingMember.toString());
    }

    @Test
    void addMemberThrowsValidationExceptionWhenCollectionIsAddedToItself() {
        final ValidationException ex = assertThrows(
                ValidationException.class,
                () -> sut.addMember(collection.getUri(), vocabulary.getUri(), collection.getUri()));
        assertThat(ex.getMessage()).containsIgnoringCase("member of itself");
    }

    @Test
    void persistSetsPrimaryLanguageForNewCollection() {
        OrderedTermCollection entity = Generator.generateOrderedTermCollection(vocabulary);
        entity.setMembers(List.of());
        entity.setPrimaryLanguage(null);
        assertNull(entity.getPrimaryLanguage());

        sut.persist(entity);

        assertEquals(vocabulary.getPrimaryLanguage(), entity.getPrimaryLanguage());
    }

    @Test
    void updateConvertsUnorderedCollectionToOrdered() {
        List<Term> members = Generator.generateTermsWithIds(5);
        TermCollection unordered = Generator.generateTermCollection(vocabulary, members);
        transactional(() -> members.forEach(t -> termRepositoryService.addRootTermToVocabulary(t, vocabulary)));
        sut.persist(unordered);

        SkosCollectionDto dto = dtoMapper.skosCollectionToDto(unordered);
        dto.setLabel(new MultilingualString());
        dto.getLabel().set(Environment.LANGUAGE, "Updated label");
        dto.addType(OrderedTermCollection_.entityClassIRI.toString());
        assertEquals(unordered.getUri(), dto.getUri());

        sut.update(dto);

        OrderedTermCollection updated =
                repositoryService.findOrdered(dto.getUri(), vocabulary).orElseThrow();
        assertNotEquals(unordered.getLabel(), updated.getLabel());
        assertEquals(dto.getLabel(), updated.getLabel());
        assertEquals(unordered.getVocabulary(), updated.getVocabulary());
        assertEquals(unordered.getPrimaryLanguage(), updated.getPrimaryLanguage());
        assertThat(updated.getMembers()).containsExactlyInAnyOrderElementsOf(unordered.getMembers());
        assertNotEquals(unordered.isOrdered(), updated.isOrdered());
    }

    @Test
    void updateConvertsOrderedCollectionToUnordered() {
        List<Term> members = Generator.generateTermsWithIds(5);
        OrderedTermCollection ordered = Generator.generateOrderedTermCollection(vocabulary, members);
        transactional(() -> members.forEach(t -> termRepositoryService.addRootTermToVocabulary(t, vocabulary)));
        sut.persist(ordered);

        SkosCollectionDto dto = dtoMapper.skosCollectionToDto(ordered);
        dto.removeType(OrderedTermCollection_.entityClassIRI.toString());
        assertEquals(ordered.getUri(), dto.getUri());

        sut.update(dto);

        TermCollection updated =
                repositoryService.findUnordered(dto.getUri(), vocabulary).orElseThrow();
        assertEquals(ordered.getLabel(), updated.getLabel());
        assertEquals(ordered.getVocabulary(), updated.getVocabulary());
        assertEquals(ordered.getPrimaryLanguage(), updated.getPrimaryLanguage());
        assertThat(updated.getMembers()).containsExactlyInAnyOrderElementsOf(ordered.getMembers());
        assertNotEquals(ordered.isOrdered(), updated.isOrdered());
    }

    @Test
    void updateDoesNotRemoveOrderedCollectionFromOtherCollectionsWhenConvertingItsType() {
        OrderedTermCollection ordered = Generator.generateOrderedTermCollection(vocabulary);
        ordered.setMembers(List.of());

        SkosCollectionDto dto = dtoMapper.skosCollectionToDto(ordered);
        dto.removeType(OrderedTermCollection_.entityClassIRI.toString());

        testUpdateDoesNotRemoveCollectionFromOtherCollectionsWhenConvertingItsType(ordered, dto);
    }

    @Test
    void updateDoesNotRemoveUnorderedCollectionFromOtherCollectionsWhenConvertingItsType() {
        TermCollection ordered = Generator.generateTermCollection(vocabulary);
        ordered.setMembers(Set.of());

        SkosCollectionDto dto = dtoMapper.skosCollectionToDto(ordered);
        dto.addType(OrderedTermCollection_.entityClassIRI.toString());

        testUpdateDoesNotRemoveCollectionFromOtherCollectionsWhenConvertingItsType(ordered, dto);
    }

    void testUpdateDoesNotRemoveCollectionFromOtherCollectionsWhenConvertingItsType(
            SkosCollection<?> collection, SkosCollectionDto dto) {
        TermCollection parentCollection = Generator.generateTermCollection(vocabulary);
        OrderedTermCollection parentOrderedCollection = Generator.generateOrderedTermCollection(vocabulary);

        parentCollection.setMembers(Set.of(collection.getUri()));
        parentOrderedCollection.setMembers(List.of(collection.getUri()));

        transactional(() -> sut.persist(collection));

        transactional(() -> {
            sut.persist(parentCollection);
            sut.persist(parentOrderedCollection);
        });

        sut.update(dto);

        SkosCollection<?> converted =
                repositoryService.find(collection.getUri(), vocabulary).orElseThrow();
        assertNotEquals(collection.isOrdered(), converted.isOrdered());

        TermCollection updatedParent = repositoryService
                .findUnordered(parentCollection.getUri(), vocabulary)
                .orElseThrow();
        OrderedTermCollection orderedParent = repositoryService
                .findOrdered(parentOrderedCollection.getUri(), vocabulary)
                .orElseThrow();

        assertThat(updatedParent.getMembers()).containsExactly(collection.getUri());
        assertThat(orderedParent.getMembers()).containsExactly(collection.getUri());
    }

    @Test
    void updatePersistsAdditionalPropertyForOrderedCollection() {
        OrderedTermCollection ordered = Generator.generateOrderedTermCollection(vocabulary);
        ordered.setMembers(new ArrayList<>());

        List<Term> members = Generator.generateTermsWithIds(5);
        transactional(() -> members.forEach(t -> {
            termRepositoryService.addRootTermToVocabulary(t, vocabulary);
            ordered.getMembers().add(t.getUri());
        }));

        sut.persist(ordered);

        final String property = DC.Terms.CREATED;
        final Set<Object> propertyValue = Set.of(OffsetDateTime.now());

        final SkosCollectionDto dto = sut.findRequiredDto(ordered.getUri(), vocabulary.getUri());
        dto.getProperties().put(property, propertyValue);

        sut.update(dto);

        SkosCollectionDto updatedDto = sut.findRequiredDto(dto.getUri(), vocabulary.getUri());
        OrderedTermCollection updated =
                repositoryService.findOrdered(ordered.getUri(), vocabulary).orElseThrow();

        assertThat(updatedDto.getProperties()).containsEntry(property, propertyValue);
        assertThat(updated.getProperties()).containsEntry(property, propertyValue);
    }

    @Test
    void updatePersistsAdditionalPropertyForUnorderedCollection() {
        TermCollection unordered = Generator.generateTermCollection(vocabulary);
        unordered.setMembers(new HashSet<>());

        List<Term> members = Generator.generateTermsWithIds(5);
        transactional(() -> members.forEach(t -> {
            termRepositoryService.addRootTermToVocabulary(t, vocabulary);
            unordered.getMembers().add(t.getUri());
        }));

        sut.persist(unordered);

        final String property = DC.Terms.CREATED;
        final Set<Object> propertyValue = Set.of(OffsetDateTime.now());

        final SkosCollectionDto dto = sut.findRequiredDto(unordered.getUri(), vocabulary.getUri());
        dto.getProperties().put(property, propertyValue);

        sut.update(dto);

        SkosCollectionDto updatedDto = sut.findRequiredDto(dto.getUri(), vocabulary.getUri());
        TermCollection updated =
                repositoryService.findUnordered(unordered.getUri(), vocabulary).orElseThrow();

        assertThat(updatedDto.getProperties()).containsEntry(property, propertyValue);
        assertThat(updated.getProperties()).containsEntry(property, propertyValue);
    }

    @Test
    void updateWithTypeConversionReplacesAdditionalProperties() {
        final String attribute = Generator.generateUriString();
        final Set<Object> originalValue = Set.of("string");
        final Set<Object> newValue = Set.of("another string");
        TermCollection unordered = Generator.generateTermCollection(vocabulary, Set.of());
        unordered.getProperties().put(attribute, originalValue);

        sut.persist(unordered);

        SkosCollectionDto dto = dtoMapper.skosCollectionToDto(unordered);
        dto.addType(OrderedTermCollection_.entityClassIRI.toString());

        assertThat(dto.getProperties()).containsEntry(attribute, originalValue);
        dto.getProperties().put(attribute, newValue);
        sut.update(dto);

        em.clear();
        em.getEntityManagerFactory().getCache().evictAll();

        OrderedTermCollection updated =
                repositoryService.findOrdered(dto.getUri(), vocabulary).orElseThrow();
        assertThat(updated.getProperties()).extractingByKey(attribute).isEqualTo(newValue);
        assertThat(updated.getProperties()).hasSize(1);
    }
}
