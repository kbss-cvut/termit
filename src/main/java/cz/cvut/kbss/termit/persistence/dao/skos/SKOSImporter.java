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
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.util.Models;
import org.eclipse.rdf4j.model.util.Values;
import org.eclipse.rdf4j.model.vocabulary.DCTERMS;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.SHACL;
import org.eclipse.rdf4j.model.vocabulary.SKOS;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.RDFParser;
import org.eclipse.rdf4j.rio.Rio;
import org.eclipse.rdf4j.rio.helpers.StatementCollector;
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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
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

    private final Model model = new LinkedHashModel();
    private final Model mappingStatements = new LinkedHashModel();
    private final ShaclValidator.ValidatorWithShapes shaclValidator;

    private final SkosCollectionDao skosCollectionDao;

    private IRI vocabularyIri;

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
        parseDataFromStreams(mediaType, inputStreams);
        validateImportData(model);

        this.vocabularyIri = resolveVocabularyIriFromImportedData();
        LOG.trace("Importing vocabulary {}.", this.vocabularyIri);
        removeTopConceptOfAssertions();
        insertHasTopConceptAssertions();
        removeSelfReferences();

        validateVocabularyIriCompatibility(providedVocabularyIri);

        final Vocabulary vocabulary = createVocabulary(rename, providedVocabularyIri);
        ensureConceptIrisAreCompatibleWithTermIt(vocabulary);
        extractSkosMappingStatements();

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
        addDataIntoRepository(vocabulary.getUri());
        notifyReferencingTerms();
        pruneDuplicateSymmetricRelationships();
        LOG.debug("Vocabulary import successfully finished.");
        final long endTime = System.currentTimeMillis();
        LOG.trace("Import of vocabulary {} took {} ms.", vocabulary.getUri(), endTime - startTime);
        return vocabulary;
    }

    private void validateImportData(Model importData) {
        LOG.trace("Validating imported data shape.");
        // This duplicates the data for the purpose of validation. Unify to a MemoryStore and rewrite the whole importer
        // if necessary
        final MemoryStore store = new MemoryStore();
        final SailRepository repository = new SailRepository(store);
        try {
            try (RepositoryConnection connection = repository.getConnection()) {
                connection.add(importData);
            }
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
        } finally {
            repository.shutDown();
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

    private void validateVocabularyIriCompatibility(URI providedVocabularyUri) {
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

    private void ensureConceptIrisAreCompatibleWithTermIt(Vocabulary vocabulary) {
        final String ns = vocabulary.getPreferredNamespaceUri();
        final char separator = ns.charAt(ns.length() - 1);
        final Statement[] statements =
                model.filter(null, RDF.TYPE, SKOS.CONCEPT).toArray(new Statement[] {});
        for (final Statement c : statements) {
            if (c.getSubject().stringValue().contains(ns)) {
                continue;
            }
            final String sIri = c.getSubject().stringValue();
            final int lastSeparator = sIri.lastIndexOf(separator);
            final String newIri = ns + sIri.substring(lastSeparator + 1);
            Utils.changeIri(c.getSubject().stringValue(), newIri, model);
        }
    }

    private void parseDataFromStreams(String mediaType, InputStream... inputStreams) {
        LOG.trace("Reading data for import.");
        final RDFFormat rdfFormat = Rio.getParserFormatForMIMEType(mediaType)
                .orElseThrow(
                        () -> new UnsupportedImportMediaTypeException("Media type '" + mediaType + "' not supported."));
        final RDFParser p = Rio.createParser(rdfFormat);
        final StatementCollector collector = new StatementCollector(model);
        p.setRDFHandler(collector);
        for (InputStream is : inputStreams) {
            try {
                p.parse(is, "");
            } catch (IOException e) {
                throw new VocabularyImportException("Unable to parse data for import.");
            }
        }
    }

    private IRI resolveVocabularyIriFromImportedData() {
        final Set<Resource> glossaryRes =
                model.filter(null, RDF.TYPE, SKOS.CONCEPT_SCHEME).subjects();
        if (glossaryRes.size() == 1) {
            final Resource glossary = glossaryRes.iterator().next();
            if (glossary.isIRI()) {
                return (IRI) glossary;
            } else {
                throw new VocabularyImportException("Blank node skos:ConceptScheme not supported.");
            }
        } else {
            throw new VocabularyImportException("No unique skos:ConceptScheme found in the provided data.");
        }
    }

    private String resolveVocabularyNamespaceFromData() {
        final Optional<String> ns =
                model
                        .filter(null, Values.iri(cz.cvut.kbss.termit.util.Vocabulary.s_p_preferredNamespaceUri), null)
                        .stream()
                        .map(s -> s.getObject().stringValue())
                        .findFirst();
        ns.ifPresent(s -> LOG.trace("Found explicit preferred namespace URI: {}", s));
        return IdentifierResolver.ensureNamespaceSeparatorTermination(ns.orElseGet(() -> {
            final String result =
                    Utils.extractVocabularyNamespaceFromTermIris(model.filter(null, RDF.TYPE, SKOS.CONCEPT).stream()
                            .map(s -> s.getSubject().stringValue())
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

    private void removeTopConceptOfAssertions() {
        LOG.trace("Removing explicit skos:topConceptOf statements.");
        model.remove(null, SKOS.TOP_CONCEPT_OF, null);
    }

    private void insertHasTopConceptAssertions() {
        LOG.trace("Generating skos:hasTopConcept assertions.");
        final List<Resource> terms = model.filter(null, RDF.TYPE, SKOS.CONCEPT).stream()
                .map(Statement::getSubject)
                .toList();
        terms.forEach(t -> {
            final List<Value> broader = model.filter(t, SKOS.BROADER, null).stream()
                    .map(Statement::getObject)
                    .toList();
            final boolean hasBroader =
                    broader.stream().anyMatch(p -> model.contains((Resource) p, RDF.TYPE, SKOS.CONCEPT));
            final List<Value> narrower = model.filter(null, SKOS.NARROWER, t).stream()
                    .map(Statement::getObject)
                    .toList();
            final boolean isNarrower =
                    narrower.stream().anyMatch(p -> model.contains((Resource) p, RDF.TYPE, SKOS.CONCEPT));
            if (!hasBroader && !isNarrower) {
                model.add(vocabularyIri, SKOS.HAS_TOP_CONCEPT, t);
            }
        });
    }

    private void removeSelfReferences() {
        LOG.trace("Removing self-referencing SKOS relationship statements.");
        final List<Resource> terms = model.filter(null, RDF.TYPE, SKOS.CONCEPT).stream()
                .map(Statement::getSubject)
                .toList();
        terms.forEach(t -> {
            model.remove(t, SKOS.RELATED, t);
            model.remove(t, SKOS.EXACT_MATCH, t);
            model.remove(t, SKOS.RELATED_MATCH, t);
            model.remove(t, SKOS.BROADER, t);
        });
    }

    /** Extracts SKOS mapping property statements from the imported model into a separate one for later processing. */
    private void extractSkosMappingStatements() {
        INFERABLE_MAPPING_PROPERTIES.stream()
                .flatMap(prop -> model.filter(null, prop, null).stream())
                .forEach(mappingStatements::add);
    }

    private void addDataIntoRepository(URI vocabularyIri) {
        final RepositoryConnection conn = em.unwrap(RepositoryConnection.class);
        assert conn.isActive();
        final IRI targetContext = conn.getValueFactory().createIRI(vocabularyIri.toString());
        LOG.debug("Importing vocabulary into context <{}>.", targetContext);
        conn.add(model, targetContext);
    }

    private Vocabulary createVocabulary(boolean rename, URI providedVocabularyUri) {
        URI newVocabularyIri;
        if (providedVocabularyUri == null) {
            newVocabularyIri = URI.create(getFreshVocabularyIri(rename, vocabularyIri.stringValue()));
            this.vocabularyIri = Values.iri(newVocabularyIri.toString());
        } else {
            newVocabularyIri = URI.create(vocabularyIri.stringValue());
        }
        final Vocabulary vocabulary = new Vocabulary();
        vocabulary.setUri(newVocabularyIri);

        setVocabularyPrimaryLanguage(vocabulary);
        setVocabularyLabel(vocabulary);
        setVocabularyDescription(vocabulary);
        setVocabularyNamespaceInfoFromData(vocabulary);
        return vocabulary;
    }

    private void setVocabularyPrimaryLanguage(Vocabulary vocabulary) {
        boolean languageSet = handleVocabularyLiteralStringProperty(vocabulary::setPrimaryLanguage);
        if (!languageSet) {
            AtomicReference<MultilingualString> labelRef = new AtomicReference<>();
            handleStringStringProperty(
                    vocabularyIri,
                    DCTERMS.TITLE,
                    labelRef::set,
                    config.getPersistence().getLanguage());
            MultilingualString label = labelRef.get();
            if (label == null
                    || label.isEmpty()
                    || label.contains(config.getPersistence().getLanguage())) {
                vocabulary.setPrimaryLanguage(config.getPersistence().getLanguage());
            } else {
                vocabulary.setPrimaryLanguage(label.getLanguages().iterator().next());
            }
        }
    }

    /**
     * Looks up the language property in the vocabulary and/or glossary and sets it as the primary language. Looks up
     * {@literal dcterms:language} in the glossary, loads the first value as string and passes it to the provided
     * consumer.
     *
     * @param consumer Consumer to accept the literal string value if found
     * @return true if the property was found and the consumer was called, false otherwise
     */
    private boolean handleVocabularyLiteralStringProperty(Consumer<String> consumer) {
        final Set<Statement> values = model.filter(vocabularyIri, DCTERMS.LANGUAGE, null);
        return values.stream()
                .filter(s -> s.getObject().isLiteral())
                .findFirst()
                .map(s -> (Literal) s.getObject())
                .map(Literal::getLabel)
                .map(value -> {
                    consumer.accept(value);
                    return true;
                })
                .orElse(false);
    }

    private String getFreshVocabularyIri(boolean rename, String newVocabularyIriBase) {
        String newVocabularyIri = stripTrailingSeparator(newVocabularyIriBase);
        if (rename) {
            newVocabularyIri = stripTrailingSeparator(
                    getUniqueIriFromBase(newVocabularyIriBase, r -> vocabularyDao.find(URI.create(r))));
            if (!newVocabularyIri.equals(newVocabularyIriBase)) {
                Utils.changeNamespace(newVocabularyIriBase, newVocabularyIri, model);
            }
        }
        return newVocabularyIri;
    }

    private void setVocabularyLabel(final Vocabulary vocabulary) {
        handleStringStringProperty(vocabularyIri, DCTERMS.TITLE, vocabulary::setLabel, vocabulary.getPrimaryLanguage());
    }

    /**
     * Looks up the specified subject's property value in the model and loads values as a multilingual string. If no
     * property is found, an empty multilingual string is passed to the consumer.
     *
     * @param subject Subject to look up
     * @param property Property to look up
     * @param consumer Consumer to accept the multilingual string
     * @param defaultLanguage The language to use when no language is specified in the string property
     */
    private boolean handleStringStringProperty(
            IRI subject, IRI property, Consumer<MultilingualString> consumer, String defaultLanguage) {
        final Set<Statement> values = model.filter(subject, property, null);
        final MultilingualString mls = new MultilingualString();
        values.stream().filter(s -> s.getObject().isLiteral()).forEach(s -> {
            final Literal obj = (Literal) s.getObject();
            mls.set(obj.getLanguage().orElse(defaultLanguage), obj.getLabel());
        });
        consumer.accept(mls);
        return !mls.isEmpty();
    }

    private void setVocabularyDescription(Vocabulary vocabulary) {
        final boolean found = handleStringStringProperty(
                Values.iri(vocabulary.getUri().toString()),
                DCTERMS.DESCRIPTION,
                vocabulary::setDescription,
                vocabulary.getPrimaryLanguage());
        if (!found) {
            handleStringStringProperty(
                    vocabularyIri, DCTERMS.DESCRIPTION, vocabulary::setDescription, vocabulary.getPrimaryLanguage());
        }
    }

    private void setVocabularyNamespaceInfoFromData(Vocabulary vocabulary) {
        namespaceResolver.setVocabularyPreferredNamespace(vocabulary, resolveVocabularyNamespaceFromData());
        // Remove namespace URI declaration from model, it will be added with Vocabulary
        model.removeAll(
                model.filter(null, Values.iri(cz.cvut.kbss.termit.util.Vocabulary.s_p_preferredNamespaceUri), null));
        final Model prefixModel =
                model.filter(null, Values.iri(cz.cvut.kbss.termit.util.Vocabulary.s_p_preferredNamespacePrefix), null);
        if (!prefixModel.isEmpty()) {
            final String prefix = prefixModel.iterator().next().getObject().stringValue();
            LOG.trace("Found preferred namespace prefix: {}", prefix);
            vocabulary.setPreferredNamespacePrefix(prefix);
            model.removeAll(prefixModel);
        }
    }

    private void notifyReferencingTerms() {
        mappingStatements.forEach(s -> {
            final String property = s.getPredicate().stringValue();
            final URI termUri = URI.create(s.getObject().stringValue());
            eventPublisher.publishEvent(new TermReferencesUpdatedEvent(this, termUri, property));
        });
        model.filter(null, SKOS.BROAD_MATCH, null).forEach(s -> {
            final URI termUri = URI.create(s.getObject().stringValue());
            eventPublisher.publishEvent(new TermReferencesUpdatedEvent(this, termUri, SKOS.NARROWER.stringValue()));
        });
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
