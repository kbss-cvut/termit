package cz.cvut.kbss.termit.persistence.dao.meta;

import cz.cvut.kbss.jopa.utils.MultilingualStringCondenser;
import cz.cvut.kbss.ontodriver.model.LangString;
import cz.cvut.kbss.termit.dto.meta.TermRelationshipAnnotation;
import cz.cvut.kbss.termit.dto.rdf.RdfRelationship;

import java.net.URI;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collector;

/** Combines instances of {@link TermRelationshipAnnotation} that share the same relationship and attribute. */
class TermRelationshipAnnotationCollector
        implements Collector<
                TermRelationshipAnnotation,
                Map<TermRelationshipAnnotationCollector.Key, TermRelationshipAnnotation>,
                List<TermRelationshipAnnotation>> {

    record Key(RdfRelationship relationship, URI attribute) {}

    @Override
    public Supplier<Map<Key, TermRelationshipAnnotation>> supplier() {
        return LinkedHashMap::new;
    }

    @Override
    public BiConsumer<Map<Key, TermRelationshipAnnotation>, TermRelationshipAnnotation> accumulator() {
        return (annotations, annotation) -> annotations.merge(
                new Key(annotation.getRelationship(), annotation.getAttribute()),
                annotation,
                TermRelationshipAnnotationCollector::mergeValues);
    }

    @Override
    public BinaryOperator<Map<Key, TermRelationshipAnnotation>> combiner() {
        return (left, right) -> {
            right.forEach(
                    (key, annotation) -> left.merge(key, annotation, TermRelationshipAnnotationCollector::mergeValues));
            return left;
        };
    }

    private static TermRelationshipAnnotation mergeValues(
            TermRelationshipAnnotation existing, TermRelationshipAnnotation additional) {
        existing.getValue().addAll(additional.getValue());
        return existing;
    }

    @Override
    public Function<Map<Key, TermRelationshipAnnotation>, List<TermRelationshipAnnotation>> finisher() {
        // Condense lang strings into multilingual strings
        return input -> input.values().stream()
                .peek(tra -> {
                    if (tra.getValue().iterator().next() instanceof LangString) {
                        final MultilingualStringCondenser mlsCondenser = new MultilingualStringCondenser();
                        tra.getValue().forEach(o -> {
                            assert o instanceof LangString;
                            mlsCondenser.add((LangString) o);
                        });
                        tra.setValue(new HashSet<>(mlsCondenser.getValues()));
                    }
                })
                .toList();
    }

    @Override
    public Set<Characteristics> characteristics() {
        return Set.of();
    }
}
