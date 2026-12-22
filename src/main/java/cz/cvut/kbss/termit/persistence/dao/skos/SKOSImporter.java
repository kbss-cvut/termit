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
import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.termit.event.TermReferencesUpdatedEvent;
import cz.cvut.kbss.termit.exception.ShaclValidationException;
import cz.cvut.kbss.termit.exception.UnsupportedOperationException;
import cz.cvut.kbss.termit.exception.importing.UnsupportedImportMediaTypeException;
import cz.cvut.kbss.termit.exception.importing.VocabularyExistsException;
import cz.cvut.kbss.termit.exception.importing.VocabularyImportException;
import cz.cvut.kbss.termit.model.Vocabulary;
import cz.cvut.kbss.termit.model.validation.ValidationResult;
import cz.cvut.kbss.termit.persistence.dao.SkosCollectionDao;
import cz.cvut.kbss.termit.persistence.dao.VocabularyDao;
import cz.cvut.kbss.termit.persistence.dao.util.DuplicateSymmetricRelationshipPruner;
import cz.cvut.kbss.termit.persistence.namespace.VocabularyNamespaceResolver;
import cz.cvut.kbss.termit.service.IdentifierResolver;
import cz.cvut.kbss.termit.service.importer.VocabularyImporter;
import cz.cvut.kbss.termit.util.Configuration;
import cz.cvut.kbss.termit.util.Utils;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.util.Models;
import org.eclipse.rdf4j.model.util.Values;
import org.eclipse.rdf4j.model.vocabulary.DCTERMS;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.SHACL;
import org.eclipse.rdf4j.model.vocabulary.SKOS;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.eclipse.rdf4j.repository.RepositoryResult;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;
import org.eclipse.rdf4j.sail.memory.MemoryStore;
import org.eclipse.rdf4j.sail.shacl.ShaclValidator;
import org.eclipse.rdf4j.sail.shacl.results.ValidationReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import jakarta.annotation.Nonnull;
import jakarta.validation.constraints.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import static cz.cvut.kbss.termit.util.Utils.getUniqueIriFromBase;

/**
 * The tool to import plain SKOS thesauri.
 *
 * <p>It takes the thesauri as a TermIt glossary and 1) creates the necessary metadata (vocabulary, model) 2) generates
 * the necessary hasTopConcept relationships based on the broader/narrower hierarchy.
 */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class SKOSImporter implements VocabularyImporter {

    private static final Logger LOG = LoggerFactory.getLogger(SKOSImporter.class);

    private static final Set<IRI> INFERABLE_MAPPING_PROPERTIES = Set.of(SKOS.EXACT_MATCH, SKOS.RELATED_MATCH);

    private final Configuration config;
    private final VocabularyDao vocabularyDao;
    private final VocabularyNamespaceResolver namespaceResolver;
    private final ApplicationEventPublisher eventPublisher;

    private final EntityManager em;

    private final ShaclValidator.ValidatorWithShapes shaclValidator;

    private final SkosCollectionDao skosCollectionDao;

    @Autowired
    public SKOSImporter(
            Configuration config,
            VocabularyDao vocabularyDao,
            VocabularyNamespaceResolver namespaceResolver,
            ApplicationEventPublisher eventPublisher,
            EntityManager em,
            SkosCollectionDao skosCollectionDao) {
        this.config = config;
        this.vocabularyDao = vocabularyDao;
        this.namespaceResolver = namespaceResolver;
        this.eventPublisher = eventPublisher;
        this.em = em;
        this.skosCollectionDao = skosCollectionDao;
        this.shaclValidator = createValidator();
    }

    private ShaclValidator.ValidatorWithShapes createValidator() {
        return ShaclValidator.builder()
                .setRdfsSubClassReasoning(false)
                .withShapes(SKOSImporter.class.getClassLoader().getResource("skos-import.shacl.ttl"), RDFFormat.TURTLE)
                .build();
    }

    @Override
    public Vocabulary importVocabulary(@Nonnull ImportConfiguration config, @Nonnull ImportInput data) {
        Objects.requireNonNull(config);
        Objects.requireNonNull(data);
        return importVocabulary(
                config.allowReIdentify(), config.vocabularyIri(), data.mediaType(), config.prePersist(), data.data());
    }

    private Vocabulary importVocabulary(
            final boolean rename,
            final URI providedVocabularyIri,
            final String mediaType,
            final Consumer<Vocabulary> prePersist,
            final InputStream... inputStreams) {
        if (inputStreams.length == 0) {
            throw new IllegalArgumentException("No input provided for importing vocabulary.");
        }
        LOG.debug("Vocabulary import started.");
        final long startTime = System.currentTimeMillis();
        final MemoryStore store = new MemoryStore();
        final SailRepository repository = new SailRepository(store);
        try (RepositoryConnection data = repository.getConnection()) {
            data.begin();
            parseDataFromStreams(data, mediaType, inputStreams);
            data.commit();
            validateImportData(store);

            final IRI vocabularyIri = resolveVocabularyIriFromImportedData(data);
            LOG.trace("Importing vocabulary {}.", vocabularyIri);
            data.begin();
            removeTopConceptOfAssertions(data);
            insertHasTopConceptAssertions(data, vocabularyIri);
            removeSelfReferences(data);
            validateVocabularyIriCompatibility(vocabularyIri, providedVocabularyIri);

            final Vocabulary vocabulary = createVocabulary(data, vocabularyIri, rename, providedVocabularyIri);
            ensureConceptIrisAreCompatibleWithTermIt(data, vocabulary);
            data.commit();

            if (providedVocabularyIri == null) {
                LOG.trace("New vocabulary {}.", vocabulary.getUri());
                ensureUniqueness(vocabulary);
            } else {
                clearVocabulary(vocabulary);
            }
            em.flush();
            em.clear();

            prePersist.accept(vocabulary);
            vocabularyDao.persist(vocabulary);
            addDataIntoRepository(data, vocabulary.getUri());
            notifyReferencingTerms(data);
            pruneDuplicateSymmetricRelationships();
            LOG.debug("Vocabulary import successfully finished.");
            LOG.trace(
                    "Import of vocabulary {} took {} ms.", vocabulary.getUri(), System.currentTimeMillis() - startTime);
            return vocabulary;
        } finally {
            repository.shutDown();
        }
    }

    private void validateImportData(MemoryStore store) {
        LOG.trace("Validating imported data shape.");
        final ValidationReport report = shaclValidator.validate(store);
        if (!report.conforms()) {
            final Model results = report.asModel();
            final List<ValidationResult> violations =
                    results.filter(report.getId(), SHACL.RESULT, null).objects().stream()
                            .map(result -> toValidationResult((Resource) result, results))
                            .toList();
            LOG.error("Validation of SKOS import data failed. Found {} violations.", violations.size());
            throw new ShaclValidationException(violations);
        }
    }

    private static ValidationResult toValidationResult(Resource result, Model report) {
        final MultilingualString message = Utils.resolveTranslations(result, SHACL.RESULT_MESSAGE, report);
        if (message.isEmpty()) {
            Models.objectLiteral(report.filter(result, SHACL.RESULT_MESSAGE, null))
                    .ifPresent(literal -> message.set(literal.getLabel()));
        }
        return new ValidationResult()
                .setTermUri(reportIri(report, result, SHACL.FOCUS_NODE))
                .setSeverity(reportIri(report, result, SHACL.RESULT_SEVERITY))
                .setIssueCauseUri(reportIri(report, result, SHACL.SOURCE_SHAPE))
                .setResultPath(reportIri(report, result, SHACL.RESULT_PATH))
                .setSourceConstraintComponent(reportIri(report, result, SHACL.SOURCE_CONSTRAINT_COMPONENT))
                .setMessage(message);
    }

    private static URI reportIri(Model report, Resource result, IRI property) {
        return Models.objectIRI(report.filter(result, property, null))
                .map(iri -> URI.create(iri.stringValue()))
                .orElse(null);
    }

    private static void validateVocabularyIriCompatibility(IRI vocabularyIri, URI providedVocabularyUri) {
        if (providedVocabularyUri != null
                && !Objects.equals(vocabularyIri.stringValue(), providedVocabularyUri.toString())) {
            throw new IllegalArgumentException(
                    "Cannot import a vocabulary into an existing one with different identifier.");
        }
    }

    private void ensureUniqueness(Vocabulary vocabulary) {
        if (vocabularyDao.exists(vocabulary.getUri())) {
            throw new VocabularyExistsException("The vocabulary IRI '" + vocabulary.getUri() + "' already exists.");
        }
    }

    private void clearVocabulary(Vocabulary newVocabulary) {
        final Optional<Vocabulary> possibleVocabulary = vocabularyDao.find(newVocabulary.getUri());
        possibleVocabulary.ifPresent(toRemove -> {
            LOG.trace("Clearing existing version of vocabulary {}.", toRemove);
            newVocabulary.setDocument(toRemove.getDocument());
            newVocabulary.setAcl(toRemove.getAcl());
            vocabularyDao.removeVocabularyKeepDocument(toRemove);
            skosCollectionDao.removeAllCollections(toRemove);
        });
    }

    private static void ensureConceptIrisAreCompatibleWithTermIt(RepositoryConnection data, Vocabulary vocabulary) {
        final String ns = vocabulary.getPreferredNamespaceUri();
        final char separator = ns.charAt(ns.length() - 1);
        for (Resource term : conceptSubjects(data, SKOS.CONCEPT)) {
            final String original = term.stringValue();
            if (original.contains(ns)) {
                continue;
            }
            final IRI replacement = Values.iri(ns + original.substring(original.lastIndexOf(separator) + 1));
            rewriteIris(data, value -> original.equals(value.stringValue()) ? replacement : value);
        }
    }

    private static void rewriteIris(RepositoryConnection data, UnaryOperator<Value> rewrite) {
        final List<Statement> originals = new ArrayList<>();
        final List<Statement> replacements = new ArrayList<>();
        try (RepositoryResult<Statement> statements = data.getStatements(null, null, null, false)) {
            for (Statement statement : statements) {
                final Resource oldSubject = statement.getSubject();
                final Resource subject = oldSubject.isIRI() ? (Resource) rewrite.apply(oldSubject) : oldSubject;
                final IRI predicate = (IRI) rewrite.apply(statement.getPredicate());
                final Value object = rewrite.apply(statement.getObject());
                if (subject != oldSubject || predicate != statement.getPredicate() || object != statement.getObject()) {
                    originals.add(statement);
                    replacements.add(
                            data.getValueFactory().createStatement(subject, predicate, object, statement.getContext()));
                }
            }
        }
        originals.forEach(statement -> data.remove(statement, statement.getContext()));
        data.add(replacements);
    }

    private void parseDataFromStreams(RepositoryConnection data, String mediaType, InputStream... inputStreams) {
        LOG.trace("Reading data for import.");
        final RDFFormat rdfFormat = Rio.getParserFormatForMIMEType(mediaType)
                .orElseThrow(
                        () -> new UnsupportedImportMediaTypeException("Media type '" + mediaType + "' not supported."));
        for (InputStream stream : inputStreams) {
            if (stream == null) {
                throw new IllegalArgumentException("No input provided for importing vocabulary.");
            }
            try {
                data.add(stream, "", rdfFormat);
            } catch (IOException e) {
                throw new VocabularyImportException("Unable to parse data for import.");
            }
        }
    }

    private static List<Resource> conceptSubjects(RepositoryConnection data, IRI type) {
        try (RepositoryResult<Statement> statements = data.getStatements(null, RDF.TYPE, type, false)) {
            return statements.stream().map(Statement::getSubject).distinct().toList();
        }
    }

    private IRI resolveVocabularyIriFromImportedData(RepositoryConnection data) {
        final List<Resource> schemes = conceptSubjects(data, SKOS.CONCEPT_SCHEME);
        if (schemes.size() != 1) {
            throw new VocabularyImportException("No unique skos:ConceptScheme found in the provided data.");
        }
        if (schemes.getFirst() instanceof IRI iri) {
            return iri;
        }
        throw new VocabularyImportException("Blank node skos:ConceptScheme not supported.");
    }

    private String resolveVocabularyNamespaceFromData(RepositoryConnection data) {
        final IRI namespaceProperty = Values.iri(cz.cvut.kbss.termit.util.Vocabulary.s_p_preferredNamespaceUri);
        final Optional<String> ns;
        try (RepositoryResult<Statement> statements = data.getStatements(null, namespaceProperty, null, false)) {
            ns = statements.stream().map(s -> s.getObject().stringValue()).findFirst();
        }
        ns.ifPresent(s -> LOG.trace("Found explicit preferred namespace URI: {}", s));
        return IdentifierResolver.ensureNamespaceSeparatorTermination(ns.orElseGet(() -> {
            final String result =
                    Utils.extractVocabularyNamespaceFromTermIris(conceptSubjects(data, SKOS.CONCEPT).stream()
                            .map(Resource::stringValue)
                            .collect(Collectors.toSet()));
            LOG.trace("Extracted namespace {} from term identifiers.", result);
            return result;
        }));
    }

    private static String stripTrailingSeparator(String str) {
        if (str.endsWith("/") || str.equals("#")) {
            return str.substring(0, str.length() - 1);
        }
        return str;
    }

    private static void removeTopConceptOfAssertions(RepositoryConnection data) {
        data.remove((Resource) null, SKOS.TOP_CONCEPT_OF, null);
    }

    private static void insertHasTopConceptAssertions(RepositoryConnection data, IRI vocabularyIri) {
        LOG.trace("Generating skos:hasTopConcept assertions.");
        for (Resource term : conceptSubjects(data, SKOS.CONCEPT)) {
            final boolean hasBroader;
            final boolean isNarrower;
            try (RepositoryResult<Statement> broader = data.getStatements(term, SKOS.BROADER, null, false);
                    RepositoryResult<Statement> narrower = data.getStatements(null, SKOS.NARROWER, term, false)) {
                hasBroader = broader.stream()
                        .anyMatch(statement ->
                                data.hasStatement((Resource) statement.getObject(), RDF.TYPE, SKOS.CONCEPT, false));
                isNarrower = narrower.stream()
                        .anyMatch(statement ->
                                data.hasStatement((Resource) statement.getObject(), RDF.TYPE, SKOS.CONCEPT, false));
            }
            if (!hasBroader && !isNarrower) {
                data.add(vocabularyIri, SKOS.HAS_TOP_CONCEPT, term);
            }
        }
    }

    private static void removeSelfReferences(RepositoryConnection data) {
        LOG.trace("Removing self-referencing SKOS relationship statements.");
        for (Resource term : conceptSubjects(data, SKOS.CONCEPT)) {
            data.remove(term, SKOS.RELATED, term);
            data.remove(term, SKOS.EXACT_MATCH, term);
            data.remove(term, SKOS.RELATED_MATCH, term);
            data.remove(term, SKOS.BROADER, term);
        }
    }

    private void addDataIntoRepository(RepositoryConnection data, URI vocabularyIri) {
        final RepositoryConnection conn = em.unwrap(RepositoryConnection.class);
        assert conn.isActive();
        final IRI targetContext = conn.getValueFactory().createIRI(vocabularyIri.toString());
        LOG.debug("Importing vocabulary into context <{}>.", targetContext);
        try (RepositoryResult<Statement> statements = data.getStatements(null, null, null, false)) {
            conn.add(statements, targetContext);
        }
    }

    private Vocabulary createVocabulary(
            RepositoryConnection data, IRI vocabularyIri, boolean rename, URI providedVocabularyIri) {
        final IRI newVocabularyIri = providedVocabularyIri == null
                ? Values.iri(getFreshVocabularyIri(data, rename, vocabularyIri.stringValue()))
                : vocabularyIri;
        final Vocabulary vocabulary = new Vocabulary();
        vocabulary.setUri(URI.create(newVocabularyIri.stringValue()));

        vocabulary.setPrimaryLanguage(resolvePrimaryLanguage(data, newVocabularyIri));
        vocabulary.setLabel(readTranslations(data, newVocabularyIri, DCTERMS.TITLE, vocabulary.getPrimaryLanguage()));
        vocabulary.setDescription(
                readTranslations(data, newVocabularyIri, DCTERMS.DESCRIPTION, vocabulary.getPrimaryLanguage()));
        setVocabularyNamespaceInfoFromData(data, vocabulary);
        return vocabulary;
    }

    private String resolvePrimaryLanguage(RepositoryConnection data, IRI vocabularyIri) {
        try (RepositoryResult<Statement> statements =
                data.getStatements(vocabularyIri, DCTERMS.LANGUAGE, null, false)) {
            for (Statement statement : statements) {
                if (statement.getObject() instanceof Literal literal) {
                    return literal.getLabel();
                }
            }
        }
        final String defaultLanguage = config.getPersistence().getLanguage();
        final MultilingualString title = readTranslations(data, vocabularyIri, DCTERMS.TITLE, defaultLanguage);
        if (title.isEmpty() || title.contains(defaultLanguage)) {
            return defaultLanguage;
        }
        return title.getLanguages().iterator().next();
    }

    private String getFreshVocabularyIri(RepositoryConnection data, boolean rename, String newVocabularyIriBase) {
        if (!rename) {
            return stripTrailingSeparator(newVocabularyIriBase);
        }
        final String newVocabularyIri = stripTrailingSeparator(
                getUniqueIriFromBase(newVocabularyIriBase, r -> vocabularyDao.find(URI.create(r))));
        if (!newVocabularyIri.equals(newVocabularyIriBase)) {
            rewriteIris(
                    data,
                    value -> value.stringValue().startsWith(newVocabularyIriBase)
                            ? Values.iri(value.stringValue().replaceFirst("^" + newVocabularyIriBase, newVocabularyIri))
                            : value);
        }
        return newVocabularyIri;
    }

    private MultilingualString readTranslations(
            RepositoryConnection data, IRI subject, IRI property, String defaultLanguage) {
        final MultilingualString translations = new MultilingualString();
        try (RepositoryResult<Statement> statements = data.getStatements(subject, property, null, false)) {
            for (Statement statement : statements) {
                if (statement.getObject() instanceof Literal literal) {
                    translations.set(literal.getLanguage().orElse(defaultLanguage), literal.getLabel());
                }
            }
        }
        return translations;
    }

    private void setVocabularyNamespaceInfoFromData(RepositoryConnection data, Vocabulary vocabulary) {
        namespaceResolver.setVocabularyPreferredNamespace(vocabulary, resolveVocabularyNamespaceFromData(data));
        // The preferred namespace declarations will be persisted with the vocabulary metadata.
        data.remove((Resource) null, Values.iri(cz.cvut.kbss.termit.util.Vocabulary.s_p_preferredNamespaceUri), null);
        final IRI prefixProperty = Values.iri(cz.cvut.kbss.termit.util.Vocabulary.s_p_preferredNamespacePrefix);
        try (RepositoryResult<Statement> statements = data.getStatements(null, prefixProperty, null, false)) {
            if (statements.hasNext()) {
                final String prefix = statements.next().getObject().stringValue();
                LOG.trace("Found preferred namespace prefix: {}", prefix);
                vocabulary.setPreferredNamespacePrefix(prefix);
            }
        }
        data.remove((Resource) null, prefixProperty, null);
    }

    private void notifyReferencingTerms(RepositoryConnection data) {
        INFERABLE_MAPPING_PROPERTIES.forEach(property -> notifyReferencingTerms(data, property, property));
        notifyReferencingTerms(data, SKOS.BROAD_MATCH, SKOS.NARROWER);
    }

    private void notifyReferencingTerms(RepositoryConnection data, IRI property, IRI eventProperty) {
        try (RepositoryResult<Statement> statements = data.getStatements(null, property, null, false)) {
            for (Statement statement : statements) {
                final URI termUri = URI.create(statement.getObject().stringValue());
                eventPublisher.publishEvent(new TermReferencesUpdatedEvent(this, termUri, eventProperty.stringValue()));
            }
        }
    }

    private void pruneDuplicateSymmetricRelationships() {
        new DuplicateSymmetricRelationshipPruner(em.unwrap(RepositoryConnection.class)).prune();
    }

    @Override
    public Vocabulary importTermTranslations(@Nonnull URI vocabularyIri, @Nonnull ImportInput data) {
        throw new UnsupportedOperationException(
                "Importing term translations from SKOS file is currently not supported.");
    }

    /**
     * Checks whether this importer supports the specified media type.
     *
     * @param mediaType Media type to check
     * @return {@code true} when media type is supported, {@code false} otherwise
     */
    public static boolean supportsMediaType(@NotNull String mediaType) {
        return Rio.getParserFormatForMIMEType(mediaType).isPresent();
    }
}
