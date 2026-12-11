package org.esupportail.esupdssclient.i18n;

import org.junit.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.Locale;
import java.util.Properties;
import java.util.ResourceBundle;

import static org.junit.Assert.*;

public class I18nTest {
    @Test
    public void explicitLanguageOverridesSystemAndUnsupportedLanguageFallsBackToEnglish() {
        assertEquals(Locale.FRANCE, I18n.resolveLocale("fr-FR", Locale.US));
        assertEquals(Locale.UK, I18n.resolveLocale("en-GB", Locale.FRANCE));
        assertEquals(Locale.FRANCE, I18n.resolveLocale(null, Locale.FRANCE));
        assertEquals(Locale.ENGLISH, I18n.resolveLocale("de-DE", Locale.FRANCE));
        assertEquals(Locale.ENGLISH, I18n.resolveLocale(null, Locale.JAPANESE));
        assertEquals(Locale.forLanguageTag("nl-BE"), I18n.resolveLocale("nl-BE", Locale.US));
    }

    @Test
    public void supportedBundlesAreCompleteAndFormattedParametersMatch() throws Exception {
        for (String name : new String[]{"api", "api-api", "https", "windowskeystore"}) {
            Properties english = read(name);
            for (String language : new String[]{"fr", "es"}) {
                Properties translated = read(name + "_" + language);
                assertEquals(name + language, english.keySet(), translated.keySet());
                for (String key : english.stringPropertyNames()) {
                    assertFalse(key, translated.getProperty(key).isBlank());
                    String pattern = english.getProperty(key);
                    if (pattern.matches("(?s).*\\{[0-9]+.*")) {
                        MessageFormat en = new MessageFormat(pattern, Locale.ENGLISH);
                        MessageFormat local = new MessageFormat(translated.getProperty(key), Locale.forLanguageTag(language));
                        assertEquals(key, en.getFormatsByArgumentIndex().length, local.getFormatsByArgumentIndex().length);
                        String formatted = local.format(new Object[]{"https://example.org/a'b", "test", "test"});
                        assertFalse(key, formatted.contains("{0}"));
                    }
                }
            }
        }
    }

    @Test
    public void savedLanguageIsAppliedAtStartupUnlessJvmPropertyOverridesIt() {
        assertEquals(Locale.forLanguageTag("es"), I18n.resolveLocale(null, "es", Locale.FRANCE));
        assertEquals(Locale.ENGLISH, I18n.resolveLocale("en", "es", Locale.FRANCE));
        assertEquals(Locale.FRANCE, I18n.resolveLocale(null, "", Locale.FRANCE));
        assertEquals(Locale.FRANCE, I18n.resolveLocale(" ", "", Locale.FRANCE));
        assertEquals(Locale.ENGLISH, I18n.resolveLocale(null, "", Locale.JAPANESE));
    }

    @Test
    public void missingRegionalTranslationUsesEnglishRootRatherThanSystemFrench() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.FRENCH);
            ResourceBundle bundle = ResourceBundle.getBundle("bundles/api", Locale.UK,
                    ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
            assertEquals("Manage associations", bundle.getString("systray.menu.dssclient.association"));
        } finally {
            Locale.setDefault(previous);
        }
    }

    private Properties read(String name) throws Exception {
        Properties result = new Properties();
        try (var stream = getClass().getResourceAsStream("/bundles/" + name + ".properties")) {
            assertNotNull(name, stream);
            try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder())) {
                result.load(reader);
            }
        }
        return result;
    }
}
