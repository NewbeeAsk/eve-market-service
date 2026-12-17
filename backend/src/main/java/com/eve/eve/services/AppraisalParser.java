package com.eve.eve.services;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * eve-043: turns text pasted from the game into (name, quantity) guesses per line. A line is
 * ambiguous on its own - "Tritanium 10" is 10 Tritanium, but a name may itself end in a number -
 * so each line yields its readings in order of preference and AppraisalService keeps the first
 * one whose name is a real item.
 *
 * Understood shapes:
 * <ul>
 *   <li>tab-separated rows (inventory, hangar, contract, cargo list): name, then quantity; an
 *       empty quantity (a single assembled item) counts as 1;</li>
 *   <li>"10 x Tritanium", "10x Tritanium", "10 Tritanium" (cargo scan);</li>
 *   <li>"Tritanium x10", "Tritanium x 10", "Tritanium 10";</li>
 *   <li>a bare name, counted as 1;</li>
 *   <li>a trailing "*" on a name, as the game's asset and inventory copies add it, is ignored;</li>
 *   <li>EFT fittings: "[Rifter, My fit]" is the ship, "[Empty High slot]" is skipped,
 *       "Launcher, Charge" counts the module.</li>
 * </ul>
 */
public final class AppraisalParser {

    /** One way of reading a line. */
    public record Reading(String name, long quantity) {
    }

    /** A non-empty input line with its readings, most likely first. Empty readings means "skip it". */
    public record Line(String text, List<Reading> readings) {
    }

    private static final String QUANTITY = "(\\d[\\d,.' ]*?)";
    private static final Pattern QUANTITY_FIRST = Pattern.compile("^" + QUANTITY + "\\s*(?:[xX\u00d7]\\s*)?\\s(.+)$");
    private static final Pattern QUANTITY_LAST = Pattern.compile("^(.+?)\\s+(?:[xX\u00d7]\\s*)?" + QUANTITY + "$");
    private static final Pattern EMPTY_EFT_SLOT = Pattern.compile("^\\[empty .+ slot]$", Pattern.CASE_INSENSITIVE);

    private AppraisalParser() {
    }

    public static List<Line> parse(String text) {
        List<Line> lines = new ArrayList<>();
        if (text == null) {
            return lines;
        }
        for (String rawLine : text.split("\\r?\\n|\\r")) {
            String line = rawLine.replace('\u00a0', ' ').replace('\u202f', ' ').strip();
            if (line.isEmpty()) {
                continue;
            }
            lines.add(new Line(line, readingsOf(line)));
        }
        return lines;
    }

    private static List<Reading> readingsOf(String line) {
        List<Reading> readings = new ArrayList<>();
        if (line.startsWith("[") && line.endsWith("]")) {
            if (!EMPTY_EFT_SLOT.matcher(line).matches()) {
                String inner = line.substring(1, line.length() - 1);
                int comma = inner.indexOf(',');
                add(readings, comma >= 0 ? inner.substring(0, comma) : inner, 1);
            }
            return readings;
        }
        if (line.contains("\t")) {
            String[] columns = line.split("\t");
            Long quantity = columns.length > 1 ? parseQuantity(columns[1]) : null;
            if (columns.length > 1 && !columns[1].isBlank() && quantity == null) {
                // Second column is not a number (some list views put the group there): name only.
                add(readings, columns[0], 1);
            } else {
                add(readings, columns[0], quantity == null ? 1 : quantity);
            }
            return readings;
        }

        add(readings, line, 1);
        Matcher first = QUANTITY_FIRST.matcher(line);
        if (first.matches()) {
            addWithQuantity(readings, first.group(2), first.group(1));
        }
        Matcher last = QUANTITY_LAST.matcher(line);
        if (last.matches()) {
            addWithQuantity(readings, last.group(1), last.group(2));
        }
        int comma = line.indexOf(',');
        if (comma > 0) {
            // EFT module with a loaded charge: "Light Missile Launcher II, Scourge Light Missile".
            add(readings, line.substring(0, comma), 1);
        }
        return readings;
    }

    private static void addWithQuantity(List<Reading> readings, String name, String quantityText) {
        Long quantity = parseQuantity(quantityText);
        if (quantity != null) {
            add(readings, name, quantity);
        }
    }

    private static void add(List<Reading> readings, String name, long quantity) {
        // The game marks some copied names with a trailing "*" (e.g. "Tritanium*	25821").
        String trimmed = name.strip().replaceAll("\\*+$", "").strip();
        if (!trimmed.isEmpty() && quantity > 0) {
            readings.add(new Reading(trimmed, quantity));
        }
    }

    /** "1,000", "1.000", "1 000", "1'000" -> 1000. Null when it is not a whole number. */
    static Long parseQuantity(String text) {
        String digits = text.strip().replaceAll("[,.' ]", "");
        if (digits.isEmpty() || !digits.chars().allMatch(Character::isDigit) || digits.length() > 15) {
            return null;
        }
        return Long.parseLong(digits);
    }
}
