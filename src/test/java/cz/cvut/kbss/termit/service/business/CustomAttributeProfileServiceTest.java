package cz.cvut.kbss.termit.service.business;

import cz.cvut.kbss.jopa.model.MultilingualString;
import cz.cvut.kbss.jopa.vocabulary.SKOS;
import cz.cvut.kbss.jopa.vocabulary.XSD;
import cz.cvut.kbss.termit.dto.CustomAttributesProfile;
import cz.cvut.kbss.termit.environment.Environment;
import cz.cvut.kbss.termit.environment.Generator;
import cz.cvut.kbss.termit.exception.importing.CustomAttributeConflictException;
import cz.cvut.kbss.termit.model.CustomAttribute;
import cz.cvut.kbss.termit.service.repository.DataRepositoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.URI;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CustomAttributeProfileServiceTest {

    @Mock
    private DataRepositoryService dataService;

    private CustomAttributeProfileService sut;

    @BeforeEach
    void setUp() {
        this.sut = new CustomAttributeProfileService(dataService);
    }

    private static CustomAttribute copyOf(CustomAttribute attribute) {
        final CustomAttribute copy =
                new CustomAttribute(attribute.getUri(), attribute.getLabel(), attribute.getComment());
        copy.setDomain(attribute.getDomain());
        copy.setRange(attribute.getRange());
        copy.setAnnotatedRelationships(attribute.getAnnotatedRelationships());
        return copy;
    }

    @Test
    void importProfilePersistsAttributesWhichDoNotExistYet() {
        final CustomAttribute first = Generator.generateCustomAttribute();
        final CustomAttribute second = Generator.generateCustomAttribute();

        sut.importProfile(profileOf(first, second));

        verify(dataService).persistCustomAttribute(first);
        verify(dataService).persistCustomAttribute(second);
        verify(dataService, never()).updateCustomAttribute(any());
    }

    @Test
    void importProfileUpdatesAttributesWhichAlreadyExist() {
        final CustomAttribute existing = Generator.generateCustomAttribute();
        final CustomAttribute updated = copyOf(existing);
        updated.setLabel(MultilingualString.create("Updated attribute", Environment.LANGUAGE));
        final CustomAttribute added = Generator.generateCustomAttribute();

        when(dataService.findAllCustomAttributes()).thenReturn(List.of(existing));

        sut.importProfile(profileOf(added, updated));

        verify(dataService).updateCustomAttribute(updated);
        verify(dataService, never()).persistCustomAttribute(updated);
        verify(dataService).persistCustomAttribute(added);
        verify(dataService, never()).updateCustomAttribute(added);
    }

    @Test
    void importProfileThrowsCustomAttributeConflictExceptionWhenExistingAttributeHasDifferentDomain() {
        final CustomAttribute existing = Generator.generateCustomAttribute();
        final CustomAttribute imported = copyOf(existing);
        imported.setDomain(URI.create(SKOS.CONCEPT_SCHEME));

        assertNotEquals(existing.getDomain(), imported.getDomain());
        when(dataService.findAllCustomAttributes()).thenReturn(List.of(existing));

        final String message = assertThrows(
                        CustomAttributeConflictException.class, () -> sut.importProfile(profileOf(imported)))
                .getMessage();
        verify(dataService, never()).persistCustomAttribute(any());
        verify(dataService, never()).updateCustomAttribute(any());
        assertTrue(message.contains("domain"));
    }

    @Test
    void importProfileThrowsCustomAttributeConflictExceptionWhenExistingAttributeHasDifferentRange() {
        final CustomAttribute existing = Generator.generateCustomAttribute();
        final CustomAttribute imported = copyOf(existing);
        imported.setRange(URI.create(XSD.INT));

        assertNotEquals(existing.getRange(), imported.getRange());
        when(dataService.findAllCustomAttributes()).thenReturn(List.of(existing));

        final String message = assertThrows(
                        CustomAttributeConflictException.class, () -> sut.importProfile(profileOf(imported)))
                .getMessage();
        verify(dataService, never()).persistCustomAttribute(any());
        verify(dataService, never()).updateCustomAttribute(any());
        assertTrue(message.contains("range"));
    }

    @Test
    void importProfileThrowsWhenCustomAttributeHasMissingIdentifier() {
        final CustomAttributesProfile profile = Generator.generateCustomAttributeProfile();
        profile.getCustomAttributes().forEach(a -> a.setUri(null));

        final Exception e = assertThrows(NullPointerException.class, () -> sut.importProfile(profile));
        assertTrue(e.getMessage().contains("identifier"));
    }

    @Test
    void importProfileThrowsWhenCustomAttributeHasMissingRange() {
        final CustomAttributesProfile profile = Generator.generateCustomAttributeProfile();
        profile.getCustomAttributes().iterator().next().setRange(null);

        final Exception e = assertThrows(NullPointerException.class, () -> sut.importProfile(profile));
        assertTrue(e.getMessage().contains("range"));
    }

    @Test
    void importProfileThrowsWhenCustomAttributeHasMissingDomain() {
        final CustomAttributesProfile profile = Generator.generateCustomAttributeProfile();
        profile.getCustomAttributes().iterator().next().setDomain(null);

        final Exception e = assertThrows(NullPointerException.class, () -> sut.importProfile(profile));
        assertTrue(e.getMessage().contains("domain"));
    }

    static CustomAttributesProfile profileOf(CustomAttribute... attributes) {
        final CustomAttributesProfile profile = Generator.generateCustomAttributeProfile();
        profile.setCustomAttributes(Set.of(attributes));
        return profile;
    }

    @Test
    void importProfileThrowsWhenCustomAttributeHasDuplicateLabel() {
        final CustomAttribute existing = Generator.generateCustomAttribute();
        existing.setLabel(MultilingualString.create("Existing label", Environment.LANGUAGE));
        final CustomAttribute conflicting = Generator.generateCustomAttribute();
        assertNotEquals(existing.getUri(), conflicting.getUri());
        conflicting.setLabel(new MultilingualString(existing.getLabel()));
        when(dataService.findAllCustomAttributes()).thenReturn(List.of(existing));

        final CustomAttributeConflictException ex =
                assertThrows(CustomAttributeConflictException.class, () -> sut.importProfile(profileOf(conflicting)));
        assertEquals("error.customAttribute.conflict.label", ex.getMessageId());
        verify(dataService, never()).persistCustomAttribute(any());
    }
}
