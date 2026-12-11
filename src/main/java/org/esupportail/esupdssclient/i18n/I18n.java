package org.esupportail.esupdssclient.i18n;

import java.text.MessageFormat;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.Set;

/** Application-wide locale, selected once at startup. Request locales never change JVM defaults. */
public final class I18n {
    public static final String LANGUAGE_PROPERTY = "esupdssclient.language";
    private static final Set<String> LANGUAGES = Set.of("en", "fr", "es", "nl");
    private static Locale LOCALE = resolveLocale(System.getProperty(LANGUAGE_PROPERTY),
            Locale.getDefault(Locale.Category.DISPLAY));
    private static final ResourceBundle.Control CONTROL =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);

    private I18n() { }

    /** Called by the launcher before creating any user interface, never when saving preferences. */
    public static void initialize(String savedLanguage) {
        LOCALE = resolveLocale(System.getProperty(LANGUAGE_PROPERTY), savedLanguage,
                Locale.getDefault(Locale.Category.DISPLAY));
    }

    static Locale resolveLocale(String override, String savedLanguage, Locale systemLocale) {
        String selected = override == null || override.isBlank() ? savedLanguage : override;
        return resolveLocale(selected, systemLocale);
    }

    static Locale resolveLocale(String languageTag, Locale systemLocale) {
        Locale requested = languageTag == null || languageTag.isBlank()
                ? systemLocale : Locale.forLanguageTag(languageTag.trim());
        return LANGUAGES.contains(requested.getLanguage()) ? requested : Locale.ENGLISH;
    }

    public static Locale locale() {
        return LOCALE;
    }

    public static ResourceBundle bundle() {
        return bundle("bundles/api");
    }

    public static ResourceBundle bundle(String name) {
        // Missing translations fall back to the root (English), never to another OS language.
        return ResourceBundle.getBundle(name, LOCALE, CONTROL);
    }

    public static String text(String key, Object... arguments) {
        String pattern = bundle().getString(key);
        return arguments.length == 0 ? pattern : new MessageFormat(pattern, LOCALE).format(arguments);
    }
}
