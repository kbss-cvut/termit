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
package cz.cvut.kbss.termit.model.validation;

import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.jopa.model.annotations.Id;
import cz.cvut.kbss.jopa.model.annotations.Namespace;
import cz.cvut.kbss.jopa.model.annotations.OWLClass;
import cz.cvut.kbss.jopa.model.annotations.OWLDataProperty;
import cz.cvut.kbss.jopa.model.annotations.OWLObjectProperty;
import cz.cvut.kbss.jopa.model.annotations.util.NonEntity;
import cz.cvut.kbss.termit.model.Term;

import java.io.Serializable;
import java.net.URI;
import java.util.Objects;

/** Validation rule violation. */
@NonEntity
@Namespace(prefix = "sh", namespace = "http://www.w3.org/ns/shacl#")
@OWLClass(iri = "sh:ValidationResult")
public class ValidationResult implements Serializable {

    @Id(generated = true)
    private URI id;

    /** Identifier of the affected term. */
    @OWLObjectProperty(iri = "sh:focusNode")
    private URI termUri;

    /** Severity of the problem. */
    @OWLObjectProperty(iri = "sh:resultSeverity")
    private URI severity;

    /** Map from language tag to the validation message in the given language. */
    @OWLDataProperty(iri = "sh:resultMessage")
    private MultilingualString message;

    /** Identifier of the cause of the issue. */
    @OWLObjectProperty(iri = "sh:sourceShape")
    private URI issueCauseUri;

    /** Identifier of the cause of the issue. */
    @OWLObjectProperty(iri = "sh:resultPath")
    private URI resultPath;

    @OWLObjectProperty(iri = "sh:sourceConstraintComponent")
    private URI sourceConstraintComponent;

    public URI getId() {
        return id;
    }

    public void setId(URI id) {
        this.id = id;
    }

    public URI getTermUri() {
        return termUri;
    }

    public ValidationResult setTermUri(URI termUri) {
        this.termUri = termUri;
        return this;
    }

    public URI getSeverity() {
        return severity;
    }

    public ValidationResult setSeverity(URI severity) {
        this.severity = severity;
        return this;
    }

    public MultilingualString getMessage() {
        return message;
    }

    public ValidationResult setMessage(MultilingualString message) {
        this.message = message;
        return this;
    }

    public URI getIssueCauseUri() {
        return issueCauseUri;
    }

    public ValidationResult setIssueCauseUri(URI issueCauseUri) {
        this.issueCauseUri = issueCauseUri;
        return this;
    }

    public URI getResultPath() {
        return resultPath;
    }

    public ValidationResult setResultPath(URI resultPath) {
        this.resultPath = resultPath;
        return this;
    }

    public URI getSourceConstraintComponent() {
        return sourceConstraintComponent;
    }

    public ValidationResult setSourceConstraintComponent(URI sourceConstraintComponent) {
        this.sourceConstraintComponent = sourceConstraintComponent;
        return this;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Term term)) {
            return false;
        }
        return Objects.equals(getId(), term.getUri());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getId());
    }
}
