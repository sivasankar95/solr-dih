package io.solrdih.plugin;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Hides passwords in the DIH XML before it is shown. */
final class Redaction {
  private static final String NAME = "[\\w.-]*(?:password|passwd|pwd|secret|token|encryptKeyFile)[\\w.-]*";
  private static final Pattern ATTRIBUTE =
      Pattern.compile("(?i)(" + NAME + "\\s*=\\s*)(\"[^\"]*\"|'[^']*')");
  /** In a JDBC URL, as a parameter or before the host. */
  private static final Pattern PARAMETER =
      Pattern.compile("(?i)([?&;,(]" + NAME + "=)(?![\"'])[^&;,)\"'\\s]*");
  private static final Pattern BEFORE_HOST = Pattern.compile("(//[^/\"'\\s:@]*:)[^/\"'\\s]*@");

  private Redaction() {}

  static String hideSecrets(String xml) {
    String s =
        ATTRIBUTE
            .matcher(xml)
            .replaceAll(
                m -> {
                  String value = m.group(2);
                  // A plain variable names a setting and shows no secret.
                  boolean variable = value.matches("[\"']\\$\\{[\\w.-]+}[\"']");
                  char quote = value.charAt(0);
                  return Matcher.quoteReplacement(
                      variable ? m.group() : m.group(1) + quote + "***" + quote);
                });
    s = PARAMETER.matcher(s).replaceAll("$1***");
    return BEFORE_HOST.matcher(s).replaceAll("$1***@");
  }
}
