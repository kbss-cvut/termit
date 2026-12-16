package cz.cvut.kbss.termit.persistence.dao;

import cz.cvut.kbss.jopa.exceptions.NoResultException;
import cz.cvut.kbss.jopa.model.EntityManager;
import cz.cvut.kbss.jopa.model.descriptors.Descriptor;
import cz.cvut.kbss.jopa.model.query.Query;
import cz.cvut.kbss.jopa.model.query.TypedQuery;
import cz.cvut.kbss.jopa.vocabulary.DC;
import cz.cvut.kbss.jopa.vocabulary.RDF;
import cz.cvut.kbss.jopa.vocabulary.SKOS;
import cz.cvut.kbss.termit.dto.SkosCollectionDto;
import cz.cvut.kbss.termit.dto.TypeAwareEntity;
import cz.cvut.kbss.termit.exception.InvalidParameterException;
import cz.cvut.kbss.termit.exception.NotFoundException;
import cz.cvut.kbss.termit.exception.PersistenceException;
import cz.cvut.kbss.termit.exception.TermItException;
import cz.cvut.kbss.termit.model.AbstractTerm_;
import cz.cvut.kbss.termit.model.Term_;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection;
import cz.cvut.kbss.termit.model.collection.OrderedTermCollection_;
import cz.cvut.kbss.termit.model.collection.SkosCollection;
import cz.cvut.kbss.termit.model.collection.SkosCollection_;
import cz.cvut.kbss.termit.model.collection.TermCollection;
import cz.cvut.kbss.termit.model.collection.TermCollection_;
import cz.cvut.kbss.termit.persistence.context.DescriptorFactory;
import cz.cvut.kbss.termit.util.Constants;
import cz.cvut.kbss.termit.util.Utils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static cz.cvut.kbss.termit.persistence.dao.util.SparqlPatterns.orderSentence;

@Repository
public class SkosCollectionDao {

    /**
     * Matches all collections (both ordered and unordered) in a vocabulary.
     *
     * @implNote Bindings are applied by {@link #bindCollectionsInVocabulary(TypedQuery, String, String, Vocabulary)}
     */
    private static final String COLLECTIONS_IN_VOCABULARY_PATTERN = """
            GRAPH ?vocabulary {
                ?collection a ?type ;
                    ?inScheme ?vocabulary .

                ?collection ?hasLabel ?primaryLabel .
                FILTER(lang(?primaryLabel) = ?primaryLanguage)

                OPTIONAL {
                    ?collection ?hasLabel ?searchLabel .
                    FILTER(lang(?searchLabel) = ?language)
                }

                BIND(IF(BOUND(?searchLabel), 0, 1) AS ?hasLabelInSearch)
                BIND(COALESCE(?searchLabel, ?primaryLabel) AS ?label)

                FILTER CONTAINS(LCASE(?label), LCASE(?searchString))
            }
            """;

    /**
     * Matches collections and terms in a vocabulary that are not members of a collection (excluding the collection
     * itself) along with their label in the vocabulary language. Collections are bound to {@code ?priority} 0, terms to
     * 1.
     *
     * @implNote Bindings are applied by {@link #bindFindNonMembersPattern(Query, URI, Vocabulary, String)}.
     *     {@code MINUS} is evaluated only once for query resulting in better performance than {@code FILTER NOT EXISTS}
     *     which is evaluated for each candidate. Keep the MINUS block at the end preventing RDF4J optimizer from
     *     promoting later filters into the MINUS block causing invalid results.
     */
    private static final String FIND_NON_MEMBERS_PATTERN = """
            GRAPH ?vocabulary {
                {
                    # a different collection in vocabulary
                    ?entity a ?collectionType , ?type .
                    FILTER(?entity != ?collection)
                    ?entity ?hasCollectionLabel ?label .
                    BIND(0 AS ?priority)
                } UNION {
                    # a term in vocabulary
                    ?entity a ?type .
                    FILTER(?type = ?termType)
                    ?entity ?hasTermLabel ?label .
                    BIND(1 AS ?priority)
                }
                ?entity ?inScheme ?vocabulary .
                FILTER(lang(?label) = ?language) .
                FILTER CONTAINS(LCASE(?label), LCASE(?searchString)) .
            }
            # filter non-members
            MINUS {
                ?collection ?hasMember|(?hasMemberList/?listRest*/?listFirst) ?entity .
            }
            """;

    /** Property identifiers representing a label of collection member */
    private static final Set<URI> MEMBER_LABEL_PROPERTIES =
            Set.of(AbstractTerm_.labelPropertyIRI.toURI(), SkosCollection_.labelPropertyIRI.toURI());

    private final EntityManager em;

    private final DescriptorFactory descriptorFactory;

    public SkosCollectionDao(EntityManager em, DescriptorFactory descriptorFactory) {
        this.em = em;
        this.descriptorFactory = descriptorFactory;
    }

    private Descriptor descriptor(Vocabulary vocabulary) {
        return descriptorFactory.assetDescriptor(vocabulary.getUri());
    }

    /**
     * Finds all collections (both ordered and unordered) whose label matches the specified search string (regardless of
     * language).
     *
     * <p>The collections are sorted by their identifier
     *
     * @param searchString (Optional) search string to filter collections by
     * @param pageable Page specification
     * @return Page of collection DTOs
     */
    public Page<SkosCollectionDto> findAll(String searchString, Pageable pageable) {
        Objects.requireNonNull(pageable);
        try {
            final TypedQuery<SkosCollectionDto> query;
            if (Utils.isBlank(searchString)) {
                query = em.createNativeQuery("""
                                                     SELECT ?c WHERE {
                                                        ?c a ?type .
                                                        FILTER NOT EXISTS { ?c a ?snapshotType . }
                                                     } ORDER BY ?c
                                                     """, SkosCollectionDto.class)
                        .setParameter("type", SkosCollection_.entityClassIRI);
            } else {
                query = em.createNativeQuery("""
                                                     SELECT ?c WHERE {
                                                        ?c a ?type ;
                                                           ?hasLabel ?label .
                                                        FILTER CONTAINS(LCASE(?label), LCASE(?searchString))
                                                        FILTER NOT EXISTS { ?c a ?snapshotType . }
                                                     }
                                                     """, SkosCollectionDto.class)
                        .setParameter("type", SkosCollection_.entityClassIRI)
                        .setParameter("searchString", searchString);
            }
            query.setParameter(
                    "snapshotType", URI.create(cz.cvut.kbss.termit.util.Vocabulary.s_c_version_of_collection));
            query.setFirstResult((int) pageable.getOffset());
            query.setMaxResults(pageable.getPageSize());
            final List<SkosCollectionDto> results = query.getResultList();
            return PageableExecutionUtils.getPage(results, pageable, () -> countAll(searchString));
        } catch (RuntimeException e) {
            throw new PersistenceException("Unable to retrieve collections.", e);
        }
    }

    private long countAll(String searchString) {
        final TypedQuery<Integer> query;
        if (Utils.isBlank(searchString)) {
            query = em.createNativeQuery("""
                                                 SELECT (COUNT(?c) AS ?cnt) WHERE {
                                                    ?c a ?type .
                                                    FILTER NOT EXISTS { ?c a ?snapshotType . }
                                                 }
                                                 """, Integer.class).setParameter("type", SkosCollection_.entityClassIRI);
        } else {
            query = em.createNativeQuery("""
                                                 SELECT (COUNT(?c) AS ?cnt) WHERE {
                                                    ?c a ?type ;
                                                       ?hasLabel ?label .
                                                    FILTER CONTAINS(LCASE(?label), LCASE(?searchString))
                                                    FILTER NOT EXISTS { ?c a ?snapshotType . }
                                                 }
                                                 """, Integer.class)
                    .setParameter("type", SkosCollection_.entityClassIRI)
                    .setParameter("searchString", searchString);
        }
        return query.setParameter(
                        "snapshotType", URI.create(cz.cvut.kbss.termit.util.Vocabulary.s_c_version_of_collection))
                .getSingleResult();
    }

    /**
     * Finds all collections (both ordered and unordered) in the given vocabulary.
     *
     * <p>The search string is matched against the collection label in the search language. Collections without a label
     * in the search language are matched by their label in the primary language of the vocabulary.
     *
     * <p>Collections with a label in the search language are placed first. Then, collections are sorted by their label
     * in the primary language of the vocabulary. The sort direction is taken from the {@code label} property of the
     * page sort specification, ascending by default.
     *
     * @param vocabulary the vocabulary of the collections
     * @param searchString string the collection label has to contain, all collections are matched when {@code null}
     * @param searchLanguage language of the search string, defaults to the vocabulary primary language when
     *     {@code null}
     * @param pageable page specification
     * @return Page of collection DTOs
     */
    public Page<SkosCollectionDto> findAll(
            Vocabulary vocabulary, String searchString, String searchLanguage, Pageable pageable) {
        Objects.requireNonNull(vocabulary.getUri(), "Vocabulary URI must not be null");
        Objects.requireNonNull(vocabulary.getPrimaryLanguage(), "Vocabulary primary language must not be null");
        try {
            final List<SkosCollectionDto> data = bindCollectionsInVocabulary(
                            em.createNativeQuery(
                                    """
                                    SELECT DISTINCT ?collection WHERE {
                                    """ + COLLECTIONS_IN_VOCABULARY_PATTERN + """
                                    } ORDER BY ?hasLabelInSearch
                                    """
                                            + buildSortClause(pageable, "?primaryLabel", "?collection"),
                                    SkosCollectionDto.class),
                            searchString,
                            searchLanguage,
                            vocabulary)
                    .setDescriptor(descriptor(vocabulary))
                    .setFirstResult((int) pageable.getOffset())
                    .setMaxResults(pageable.getPageSize())
                    .getResultList();
            return PageableExecutionUtils.getPage(
                    data, pageable, () -> countAll(searchString, searchLanguage, vocabulary));
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to find all SKOS collections in Vocabulary " + Utils.uriToString(vocabulary.getUri()), e);
        }
    }

    /**
     * Counts all collections (both ordered and unordered) in the given vocabulary matching the search string.
     *
     * @param searchString string the collection label has to contain
     * @param searchLanguage language of the search string
     * @param vocabulary the vocabulary of the collections
     * @return the total number of collections
     * @see #findAll(Vocabulary, String, String, Pageable)
     */
    private long countAll(String searchString, String searchLanguage, Vocabulary vocabulary) {
        return bindCollectionsInVocabulary(
                        em.createNativeQuery(
                                "SELECT (COUNT(DISTINCT ?collection) AS ?count) WHERE { "
                                        + COLLECTIONS_IN_VOCABULARY_PATTERN + " }",
                                Long.class),
                        searchString,
                        searchLanguage,
                        vocabulary)
                .getSingleResult();
    }

    private <T> TypedQuery<T> bindCollectionsInVocabulary(
            TypedQuery<T> query, String searchString, String searchLanguage, Vocabulary vocabulary) {
        if (searchString == null) {
            searchString = "";
        }
        if (searchLanguage == null) {
            searchLanguage = vocabulary.getPrimaryLanguage();
        }
        return query.setParameter("vocabulary", vocabulary.getUri())
                .setParameter("inScheme", SkosCollection_.vocabularyPropertyIRI)
                .setParameter("type", SkosCollection_.entityClassIRI)
                .setParameter("hasLabel", SkosCollection_.labelPropertyIRI.toURI())
                .setParameter("language", searchLanguage)
                .setParameter("primaryLanguage", vocabulary.getPrimaryLanguage())
                .setParameter("searchString", searchString);
    }

    /**
     * Finds DTO describing the SKOS collection identified by {@code collectionUri}
     *
     * @param collectionUri the identifier of the SKOS collection
     * @return {@link SkosCollectionDto} if found, or empty optional if no collection with the identifier exists.
     */
    public Optional<SkosCollectionDto> findDto(URI collectionUri) {
        try {
            return Optional.ofNullable(em.find(SkosCollectionDto.class, collectionUri))
                    .map(dto -> {
                        em.detach(dto);
                        return dto;
                    });
        } catch (RuntimeException e) {
            throw new PersistenceException("Failed to find SKOS collection DTO " + Utils.uriToString(collectionUri), e);
        }
    }

    /**
     * Retrieves the collection of the requested type.
     *
     * @param clazz the type of the collection
     * @param collectionUri the identifier of the collection
     * @param vocabulary the vocabulary of the collection
     * @param <T> {@link TermCollection} or {@link OrderedTermCollection}
     * @return the collection wrapped in an {@code Optional}
     * @implNote Note that ordered collection can be represented as unordered, but its updates are in such case
     *     prohibited.
     */
    public <T extends SkosCollection<?>> Optional<T> find(Class<T> clazz, URI collectionUri, Vocabulary vocabulary) {
        try {
            return Optional.ofNullable(em.find(clazz, collectionUri, descriptor(vocabulary)));
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to find SKOS collection " + Utils.uriToString(collectionUri) + " using type "
                            + clazz.getSimpleName(),
                    e);
        }
    }

    /**
     * Resolves a page of members of the ordered collection along with their type.
     *
     * @param collection the collection whose members should be resolved
     * @param pageable page specification
     * @return members of the requested page in the order of the collection
     */
    public List<TypeAwareEntity> findMembers(OrderedTermCollection collection, Pageable pageable) {
        if (pageable.isUnpaged() || pageable.getSort().isSorted()) {
            throw new InvalidParameterException("Page specification must be paged and unsorted! "
                    + "Ordered collections are always sorted by the collection order.");
        }
        try {
            final List<URI> identifiers = collection.getMembers().stream()
                    .skip(pageable.getOffset())
                    .limit(pageable.getPageSize())
                    .toList();
            Vocabulary reference = new Vocabulary(collection.getVocabulary());
            return findEntitiesWithType(identifiers, reference);
        } catch (TermItException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to find typed members of ordered SKOS collection " + Utils.uriToString(collection.getUri()),
                    e);
        }
    }

    /**
     * Resolves a page of members of the unordered collection along with their type.
     *
     * <p>Members are sorted by their label in the vocabulary primary language ({@link SKOS#PREF_LABEL} of terms,
     * {@link DC.Terms#TITLE} of collections). The sort direction is taken from the {@code label} property of the page
     * sort specification, ascending by default.
     *
     * @param collection the collection whose members should be resolved
     * @param pageable page specification
     * @return members of the requested page sorted by their label in the primary language
     */
    public List<TypeAwareEntity> findMembers(TermCollection collection, Pageable pageable) {
        Objects.requireNonNull(collection.getUri(), "SKOS collection uri must not be null");
        Objects.requireNonNull(collection.getPrimaryLanguage(), "Primary language of the collection must not be null");
        try {
            final List<URI> identifiers = em.createNativeQuery(
                            """
                                                            SELECT DISTINCT ?member WHERE {
                                                                ?collection ?hasMember ?member .
                                                                OPTIONAL {
                                                                    ?member ?hasLabel ?label .
                                                                    FILTER(?hasLabel IN (?labelProperties))
                                                                    FILTER(lang(?label) = ?primaryLanguage)
                                                                }
                                                            } ORDER BY
                                                            """ + buildSortClause(pageable, "?label", "?member"), URI.class)
                    .setParameter("collection", collection.getUri())
                    .setParameter("hasMember", TermCollection_.membersPropertyIRI.toURI())
                    .setParameter("labelProperties", MEMBER_LABEL_PROPERTIES)
                    .setParameter("primaryLanguage", collection.getPrimaryLanguage())
                    .setFirstResult((int) pageable.getOffset())
                    .setMaxResults(pageable.getPageSize())
                    .getResultList();
            Vocabulary reference = new Vocabulary(collection.getVocabulary());
            return findEntitiesWithType(identifiers, reference);
        } catch (TermItException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to find typed members of SKOS collection " + Utils.uriToString(collection.getUri()), e);
        }
    }

    /**
     * Builds the sort clause for {@link #findAll(Vocabulary, String, String, Pageable)} and
     * {@link #findMembers(TermCollection, Pageable)}, sorting by the label and then by the entity identifier in the
     * direction requested for the {@code label} property.
     *
     * @param label the variable representing the label used for sorting, e.g. {@code "?label"}
     * @param entity the variable representing the sorted entity, e.g. {@code "?member"}
     */
    private static String buildSortClause(Pageable pageable, String label, String entity) {
        final Sort.Order labelOrder = pageable.getSort().getOrderFor("label");
        final String direction = labelOrder != null && labelOrder.isDescending() ? "DESC" : "ASC";
        return direction + "(" + orderSentence("STR(" + label + ")") + ") " + direction + "(" + entity + ")";
    }

    /**
     * Resolves types of the given entities from the specified vocabulary.
     *
     * @param identifiers identifiers of the entities
     * @param vocabulary vocabulary of the entities
     * @return entities in the order of {@code identifiers}
     * @throws NotFoundException if any of the entities is not found in the vocabulary
     */
    public List<TypeAwareEntity> findEntitiesWithType(Collection<URI> identifiers, Vocabulary vocabulary) {
        if (identifiers == null || identifiers.isEmpty()) {
            return List.of();
        }
        try {
            @SuppressWarnings("unchecked")
            final List<TypeAwareEntity> entities =
                    entitiesWithTypeQuery(identifiers, vocabulary).getResultList();
            if (entities.size() != identifiers.size()) {
                final Set<URI> foundEntities =
                        entities.stream().map(TypeAwareEntity::getUri).collect(Collectors.toSet());
                final String missing = identifiers.stream()
                        .filter(Predicate.not(foundEntities::contains))
                        .map(Utils::uriToString)
                        .collect(Collectors.joining(", "));
                throw new NotFoundException("Resource(s) not found: " + missing);
            }
            // map of entity URI to the type aware entity
            final Map<URI, TypeAwareEntity> byUri =
                    entities.stream().collect(Collectors.toMap(TypeAwareEntity::getUri, Function.identity()));
            // extract type aware entity from the map in the requested identifiers order
            return identifiers.stream()
                    .map(byUri::get)
                    .map(Objects::requireNonNull)
                    .toList();
        } catch (TermItException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to find typed entities with identifiers: "
                            + identifiers.stream().map(Utils::uriToString).collect(Collectors.joining(", ")),
                    e);
        }
    }

    /**
     * Resolves the type of the given collection.
     *
     * @param collectionUri the identifier of the collection
     * @param vocabulary the vocabulary of the collection
     * @return {@link TermCollection} or {@link OrderedTermCollection} or {@code null}
     */
    public Class<? extends SkosCollection<?>> findCollectionType(URI collectionUri, Vocabulary vocabulary) {
        try {
            final TypeAwareEntity entity = (TypeAwareEntity)
                    entitiesWithTypeQuery(Set.of(collectionUri), vocabulary).getSingleResult();
            if (entity != null) {
                if (entity.isOrderedCollection()) {
                    return OrderedTermCollection.class;
                }
                if (entity.isCollection()) {
                    return TermCollection.class;
                }
            }
        } catch (NoResultException e) {
            return null;
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to find type for SKOS collection: " + Utils.uriToString(collectionUri), e);
        }
        return null;
    }

    /**
     * Constructs query returning {@link TypeAwareEntity} that are linked to the {@code vocabulary} via
     * {@link SKOS#IN_SCHEME inScheme}
     *
     * @param identifiers identifiers of entities to find
     * @param vocabulary vocabulary of the entities
     */
    private Query entitiesWithTypeQuery(Collection<URI> identifiers, Vocabulary vocabulary) {
        Objects.requireNonNull(vocabulary);
        Objects.requireNonNull(identifiers);
        return em.createNativeQuery("""
                                            SELECT ?entity (GROUP_CONCAT(DISTINCT STR(?type); SEPARATOR="%s") AS ?types) WHERE {
                                                ?entity a ?type ;
                                                    ?inScheme ?vocabulary .
                                                FILTER(?entity IN (?ids))
                                            } GROUP BY ?entity
                                            """.formatted(Constants.GROUP_CONCAT_SEPARATOR), TypeAwareEntity.RESULTSET_MAPPING)
                .setParameter("inScheme", URI.create(SKOS.IN_SCHEME))
                .setParameter("vocabulary", vocabulary.getUri())
                .setParameter("ids", identifiers);
    }

    /**
     * Updates the given SKOS collection in the given vocabulary.
     *
     * @param skosCollection the SKOS collection to update
     * @param vocabulary the vocabulary of the collection
     * @implNote Evicts cache for the respective {@link SkosCollectionDto} in the vocabulary and default context
     */
    public void update(SkosCollection<?> skosCollection, Vocabulary vocabulary) {
        try {
            em.merge(skosCollection, descriptor(vocabulary));
            evictCache(skosCollection, vocabulary);
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to update SKOS collection " + Utils.uriToString(skosCollection.getUri()) + " in vocabulary "
                            + Utils.uriToString(vocabulary.getUri()),
                    e);
        }
    }

    private void evictCache(SkosCollection<?> collection, Vocabulary vocabulary) {
        em.getEntityManagerFactory()
                .getCache()
                .evict(SkosCollectionDto.class, collection.getUri(), vocabulary.getUri());
        em.getEntityManagerFactory().getCache().evict(SkosCollectionDto.class, collection.getUri(), null);

        em.getEntityManagerFactory().getCache().evict(collection.getClass(), collection.getUri(), vocabulary.getUri());
        em.getEntityManagerFactory().getCache().evict(collection.getClass(), collection.getUri(), null);
    }

    /**
     * Persists the given SKOS collection in the given vocabulary
     *
     * @param skosCollection the SKOS collection to persist
     * @param vocabulary the vocabulary of the SKOS collection
     */
    public void persist(SkosCollection<?> skosCollection, Vocabulary vocabulary) {
        try {
            em.persist(skosCollection, descriptor(vocabulary));
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to persist SKOS collection " + Utils.uriToString(skosCollection.getUri())
                            + " in vocabulary " + Utils.uriToString(vocabulary.getUri()),
                    e);
        }
    }

    /**
     * Removes the specified collection from the context of the specified vocabulary.
     *
     * @param skosCollection the collection to remove
     * @param vocabulary the vocabulary of the collection
     */
    public void remove(SkosCollection<?> skosCollection, Vocabulary vocabulary) {
        Objects.requireNonNull(skosCollection.getUri(), "Collection identifier must not be null!");
        try {
            em.remove(skosCollection);
            evictCache(skosCollection, vocabulary);
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to remove SKOS collection " + Utils.uriToString(skosCollection.getUri())
                            + " from vocabulary " + Utils.uriToString(vocabulary.getUri()),
                    e);
        }
    }

    /**
     * Checks whether a SKOS collection with the given identifier exists.
     *
     * @param collectionUri the identifier of the SKOS collection to check
     * @return {@code true} when a collection already exists, {@code false} otherwise
     */
    public boolean exists(URI collectionUri) {
        Objects.requireNonNull(collectionUri);
        try {
            return em.createNativeQuery("ASK { ?x a ?type . }", Boolean.class)
                    .setParameter("x", collectionUri)
                    .setParameter("type", TermCollection_.entityClassIRI)
                    .getSingleResult();
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to check existence of SKOS collection " + Utils.uriToString(collectionUri), e);
        }
    }

    /**
     * Finds possible collection members (Terms or other Collections) from the vocabulary that are not already present
     * in the collection.
     *
     * <p>All collections are placed before terms, both are sorted by their label. The sort direction is taken from the
     * {@code label} property of the page sort specification, ascending by default.
     *
     * @param collectionUri the collection whose members should be excluded
     * @param vocabulary vocabulary of the collection
     * @param searchString string by which to filter the entities (label), may be {@code null}
     * @param pageRequest page request
     * @return Page of entities with their types that can be added to the collection
     */
    public Page<TypeAwareEntity> findNonMembers(
            URI collectionUri, Vocabulary vocabulary, String searchString, Pageable pageRequest) {
        Objects.requireNonNull(collectionUri, "Collection identifier must not be null");
        Objects.requireNonNull(vocabulary.getUri(), "Vocabulary URI must not be null");
        Objects.requireNonNull(vocabulary.getPrimaryLanguage(), "Vocabulary primary language must not be null");
        try {
            final Query query = em.createNativeQuery(
                    """
                            SELECT ?entity (GROUP_CONCAT(DISTINCT STR(?type); SEPARATOR="%s") AS ?types) WHERE {
                            """.formatted(Constants.GROUP_CONCAT_SEPARATOR)
                            + FIND_NON_MEMBERS_PATTERN + """
                            } GROUP BY ?entity ?priority ?label
                            ORDER BY ASC(?priority)
                            """ + buildSortClause(pageRequest, "?label", "?entity"),
                    TypeAwareEntity.RESULTSET_MAPPING);
            bindFindNonMembersPattern(query, collectionUri, vocabulary, searchString);
            @SuppressWarnings("unchecked")
            final List<TypeAwareEntity> data = query.setFirstResult((int) pageRequest.getOffset())
                    .setMaxResults(pageRequest.getPageSize())
                    .getResultList();
            return PageableExecutionUtils.getPage(
                    data, pageRequest, () -> countNonMembers(collectionUri, vocabulary, searchString));
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to find add non members of SKOS collection " + Utils.uriToString(collectionUri), e);
        }
    }

    /** Counts all possible collection members matched by {@link #findNonMembers(URI, Vocabulary, String, Pageable)}. */
    private long countNonMembers(URI collectionUri, Vocabulary vocabulary, String searchString) {
        final TypedQuery<Long> query = em.createNativeQuery(
                "SELECT (COUNT(DISTINCT ?entity) AS ?count) WHERE { " + FIND_NON_MEMBERS_PATTERN + " }", Long.class);
        bindFindNonMembersPattern(query, collectionUri, vocabulary, searchString);
        return query.getSingleResult();
    }

    private void bindFindNonMembersPattern(Query query, URI collectionUri, Vocabulary vocabulary, String searchString) {
        if (searchString == null) {
            searchString = "";
        }
        query.setParameter("collection", collectionUri)
                .setParameter("hasMember", TermCollection_.membersPropertyIRI)
                .setParameter("hasMemberList", OrderedTermCollection_.membersPropertyIRI)
                .setParameter("listRest", URI.create(RDF.REST))
                .setParameter("listFirst", URI.create(RDF.FIRST))
                .setParameter("vocabulary", vocabulary.getUri())
                .setParameter("inScheme", SkosCollection_.vocabularyPropertyIRI)
                .setParameter("language", vocabulary.getPrimaryLanguage())
                .setParameter("collectionType", SkosCollection_.entityClassIRI)
                .setParameter("hasCollectionLabel", SkosCollection_.labelPropertyIRI)
                .setParameter("termType", Term_.entityClassIRI)
                .setParameter("hasTermLabel", Term_.labelPropertyIRI)
                .setParameter("searchString", searchString);
    }

    /**
     * Finds all collections which contain the given member.
     *
     * @param memberUri the member identifier to search
     * @return List of <b>partial</b> collection DTOs with only {@code uri}, {@code types} and {@code vocabulary} set.
     */
    public List<SkosCollectionDto> findCollectionsWithMember(URI memberUri) {
        Objects.requireNonNull(memberUri, "Member URI must not be null");
        try {
            final Query query = em.createNativeQuery(
                            """
                                                  SELECT DISTINCT ?collection ?vocabulary (GROUP_CONCAT(DISTINCT STR(?type); SEPARATOR="%s") AS ?types) WHERE {
                                                      GRAPH ?vocabulary {
                                                          ?collection a ?collectionType ;
                                                              ?hasMember|(?hasMemberList/?listRest*/?listFirst) ?member ;
                                                              ?inVocabulary ?vocabulary .
                                                          ?collection a ?type .
                                                      }
                                                  } GROUP BY ?collection ?vocabulary
                                                  """.formatted(Constants.GROUP_CONCAT_SEPARATOR),
                            SkosCollectionDto.COLLECTION_WITH_VOCABULARY_MAPPING)
                    .setParameter("hasMember", TermCollection_.membersPropertyIRI)
                    .setParameter("hasMemberList", OrderedTermCollection_.membersPropertyIRI)
                    .setParameter("listRest", URI.create(RDF.REST))
                    .setParameter("listFirst", URI.create(RDF.FIRST))
                    .setParameter("collectionType", SkosCollection_.entityClassIRI)
                    .setParameter("member", memberUri)
                    .setParameter("inVocabulary", SkosCollection_.vocabularyPropertyIRI);

            @SuppressWarnings("unchecked")
            final List<SkosCollectionDto> result = query.getResultList();
            return result;
        } catch (RuntimeException e) {
            throw new PersistenceException("Failed to find collections with member " + Utils.uriToString(memberUri), e);
        }
    }

    /**
     * Detaches the given SKOS collection from persistence context.
     *
     * @param collection the managed entity to detach
     * @see EntityManager#detach(Object)
     */
    public void detach(SkosCollection<?> collection) {
        em.detach(collection);
    }

    /** Forcefully removes all collections from the specified vocabulary */
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeAllCollections(Vocabulary vocabulary) {
        try {
            em.createNativeQuery("""
                                             DELETE {
                                                 GRAPH ?vocabulary {
                                                     ?collection ?predicate ?object .
                                                     ?listNode ?listPredicate ?listObject .
                                                 }
                                             } WHERE {
                                                 GRAPH ?vocabulary {
                                                     ?collection a ?collectionType ;
                                                         ?inVocabulary ?vocabulary .
                                                     {
                                                         # triples of the collection itself
                                                         ?collection ?predicate ?object .
                                                     } UNION {
                                                         # triples of the list nodes holding members of an ordered collection
                                                         ?collection ?hasMemberList/?listRest* ?listNode .
                                                         ?listNode ?listPredicate ?listObject .
                                                     }
                                                 }
                                             }
                                         """)
                    .setParameter("vocabulary", vocabulary.getUri())
                    .setParameter("collectionType", SkosCollection_.entityClassIRI)
                    .setParameter("inVocabulary", SkosCollection_.vocabularyPropertyIRI)
                    .setParameter("hasMemberList", OrderedTermCollection_.membersPropertyIRI)
                    .setParameter("listRest", URI.create(RDF.REST))
                    .executeUpdate();
        } catch (RuntimeException e) {
            throw new PersistenceException(
                    "Failed to remove all collections from vocabulary: " + Utils.uriToString(vocabulary.getUri()), e);
        }
    }

    public void flushAndClear() {
        em.flush();
        em.clear();
    }
}
