package cz.cvut.kbss.termit.exception;

import cz.cvut.kbss.termit.model.validation.ValidationResult;

import java.util.List;

/** Wraps SHACL validation result that indicates violation of the shapes model. */
public class ShaclValidationException extends TermItException {

    private final List<ValidationResult> violations;

    public ShaclValidationException(List<ValidationResult> violations) {
        super("Data failed SHACL validation.");
        this.violations = List.copyOf(violations);
    }

    public List<ValidationResult> getViolations() {
        return violations;
    }
}
