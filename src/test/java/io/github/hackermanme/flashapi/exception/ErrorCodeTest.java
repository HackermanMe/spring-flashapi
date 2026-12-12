package io.github.hackermanme.flashapi.exception;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Locale;
import java.util.ResourceBundle;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorCodeTest {

    private static String pattern(ErrorCode code, Locale locale) {
        return ResourceBundle.getBundle("flashapi.errors", locale).getString(code.name());
    }

    @ParameterizedTest
    @EnumSource
    void everyCodeHasATextInEachLanguage(ErrorCode code) {
        String english = pattern(code, Locale.ROOT);
        String french = pattern(code, Locale.FRENCH);
        assertThat(french).isNotEqualTo(english);
        for (String argument : new String[]{"{0}", "{1}"}) {
            assertThat(french.contains(argument)).isEqualTo(english.contains(argument));
        }
        // a lone quote would be swallowed, with the arguments after it
        assertThat(english + french).doesNotContainPattern(Pattern.compile("(?<!')'(?!')"));
    }
}
