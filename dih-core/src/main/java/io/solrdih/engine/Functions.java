package io.solrdih.engine;

import io.solrdih.DihException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The functions Solr 8 offered as {@code ${dataimporter.functions.name(...)}}. */
final class Functions {
  static final Map<String, Extensions.Evaluator> BUILT_IN =
      Map.of(
          "escapeSql", Functions::escapeSql,
          "encodeUrl",
          (a, v) -> URLEncoder.encode(only("encodeUrl", a, v), StandardCharsets.UTF_8),
          "escapeQueryChars",
          (a, v) -> only("escapeQueryChars", a, v).replaceAll("([\\\\+\\-!():^\\[\\]\"{}~*?|&;/\\s])", "\\\\$1"),
          "formatDate", Functions::formatDate);

  private static final Pattern MATH = Pattern.compile("([+-]\\d+|/)([A-Z]+)");

  private Functions() {}

  private static String escapeSql(String arguments, Variables v) {
    return only("escapeSql", arguments, v)
        .replace("'", "''")
        .replace("\"", "\"\"")
        .replace("\\", "\\\\");
  }

  private static String only(String function, String arguments, Variables v) {
    List<Arg> args = parse(arguments);
    if (args.size() != 1) {
      throw new DihException(function + " needs exactly one argument");
    }
    return args.get(0).text(v);
  }

  /** {@code formatDate(date, pattern[, locale[, time zone]])}; a quoted date is date math. */
  private static String formatDate(String arguments, Variables v) {
    List<Arg> args = parse(arguments);
    if (args.size() < 2 || args.size() > 4) {
      throw new DihException("formatDate needs two to four arguments");
    }
    Locale locale =
        args.size() > 2
            ? Locale.forLanguageTag(args.get(2).text(v).replace('_', '-'))
            : Locale.ENGLISH;
    TimeZone zone = TimeZone.getDefault();
    if (args.size() == 4) {
      String id = args.get(3).text(v);
      if (!Arrays.asList(TimeZone.getAvailableIDs()).contains(id)) {
        throw new DihException("formatDate: unknown time zone " + id);
      }
      zone = TimeZone.getTimeZone(id);
    }
    Arg first = args.get(0);
    Object value = first.quoted ? null : v.lookup(first.value);
    Date date;
    if (first.quoted) {
      date = dateMath(first.value, zone.toZoneId());
    } else if (value instanceof Date d) {
      date = d;
    } else {
      try {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", locale);
        f.setTimeZone(zone);
        date = f.parse(value == null ? "" : value.toString());
      } catch (ParseException e) {
        throw new DihException("formatDate cannot read the date in " + first.value, e);
      }
    }
    SimpleDateFormat out = new SimpleDateFormat(args.get(1).text(v), locale);
    out.setTimeZone(zone);
    return out.format(date);
  }

  /** Solr date math from now, such as {@code NOW-3DAYS/HOUR}. */
  static Date dateMath(String text, ZoneId zone) {
    String rest = text.startsWith("NOW") ? text.substring(3) : text;
    ZonedDateTime t = ZonedDateTime.now(zone);
    Matcher m = MATH.matcher(rest);
    int at = 0;
    while (m.find() && m.start() == at) {
      at = m.end();
      ChronoUnit unit = unit(m.group(2), text);
      if (!m.group(1).equals("/")) {
        t = t.plus(Long.parseLong(m.group(1)), unit);
      } else if (unit == ChronoUnit.YEARS) {
        t = t.withDayOfYear(1).truncatedTo(ChronoUnit.DAYS);
      } else if (unit == ChronoUnit.MONTHS) {
        t = t.withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS);
      } else {
        t = t.truncatedTo(unit);
      }
    }
    if (at != rest.length()) {
      throw new DihException("Invalid date math: " + text);
    }
    return Date.from(t.toInstant());
  }

  private static ChronoUnit unit(String name, String text) {
    return switch (name) {
      case "YEAR", "YEARS" -> ChronoUnit.YEARS;
      case "MONTH", "MONTHS" -> ChronoUnit.MONTHS;
      case "DAY", "DAYS", "DATE" -> ChronoUnit.DAYS;
      case "HOUR", "HOURS" -> ChronoUnit.HOURS;
      case "MINUTE", "MINUTES" -> ChronoUnit.MINUTES;
      case "SECOND", "SECONDS" -> ChronoUnit.SECONDS;
      case "MILLI", "MILLIS", "MILLISECOND", "MILLISECONDS" -> ChronoUnit.MILLIS;
      default -> throw new DihException("Invalid date math: " + text);
    };
  }

  /** A quoted text, or a bare variable name or number. */
  private record Arg(String value, boolean quoted) {
    String text(Variables v) {
      if (quoted) {
        return value;
      }
      if (Character.isDigit(value.charAt(0))) {
        return String.valueOf(Double.parseDouble(value)); // Solr 8 reads every number as a double
      }
      Object o = v.lookup(value);
      return o == null ? "" : o.toString();
    }
  }

  private static List<Arg> parse(String arguments) {
    List<Arg> out = new ArrayList<>();
    String s = arguments.trim();
    int i = 0;
    while (i < s.length()) {
      int end;
      if (s.charAt(i) == '\'') {
        end = i + 1;
        while (end < s.length() && (s.charAt(end) != '\'' || s.charAt(end - 1) == '\\')) {
          end++;
        }
        if (end == s.length()) {
          throw new DihException("Unclosed quote in function arguments: " + arguments);
        }
        out.add(new Arg(s.substring(i + 1, end).replace("\\'", "'"), true));
        end = s.indexOf(',', end);
      } else {
        end = s.indexOf(',', i);
        String bare = s.substring(i, end < 0 ? s.length() : end).trim();
        if (bare.isEmpty()) {
          throw new DihException("Empty function argument: " + arguments);
        }
        out.add(new Arg(bare, false));
      }
      if (end < 0) {
        break;
      }
      i = end + 1;
      while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
        i++;
      }
    }
    return out;
  }
}
