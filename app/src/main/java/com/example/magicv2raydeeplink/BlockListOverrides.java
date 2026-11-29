package com.example.magicv2raydeeplink;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Builds the {@code overrides} JSON of the "Magic AdBlock" example (Magic V2Ray API level 3): ONE routing rule that
 * sends every listed domain to {@code block}, put in front of the user's own rules for the length of the session.
 *
 * <pre>
 * {"routing":{"mode":"prepend","rules":[{"domain":["domain:a.com","domain:b.com", ...],
 *                                        "outboundTag":"block","remarks":"Magic AdBlock"}]}}
 * </pre>
 *
 * Why this needs level 3: a block list easily has tens of thousands of domains. Level 2 capped the overrides at
 * 500 rules / 256 KB and a rule's {@code domain} was one string; level 3 accepts any number of entries, a
 * {@code domain} given as a JSON array, and the JSON itself in a file ({@code overridesUri}, up to
 * {@link #MAX_FILE_BYTES}) because an intent cannot carry more than about 1 MB.
 *
 * Plain Java on purpose (no Android, no JSON library): the host tests run it, and the output is streamed to a
 * {@link Writer} so a big list never has to sit in memory twice.
 */
final class BlockListOverrides {

    /** Label shown in Magic V2Ray's Routing tab. */
    static final String REMARKS = "Magic AdBlock";

    /** Ceiling of the overrides file in Magic V2Ray (api.limits.overridesFileBytes). */
    static final long MAX_FILE_BYTES = 64L * 1024 * 1024;

    /** What the level 2 text extra could carry: the reason this example sends a file instead. */
    static final int LEVEL2_EXTRA_BYTES = 256 * 1024;

    /** Labels of [a-z0-9_-], at least two, and the last one has a letter (so an IPv4 address is never a domain). */
    private static final Pattern DOMAIN = Pattern.compile("([a-z0-9_-]+\\.)+[a-z0-9_-]*[a-z][a-z0-9_-]*");
    private static final Pattern IP = Pattern.compile("[0-9a-f.:]+");

    private BlockListOverrides() {
    }

    /**
     * One line of a block list -> a domain, or null when the line says nothing usable. Accepts a hosts file line
     * ({@code 0.0.0.0 ads.example.com}), a plain domain ({@code ads.example.com}) and an Adblock style
     * {@code ||ads.example.com^}; {@code #} and {@code !} start a comment.
     */
    static String parseLine(String line) {
        if (line == null) return null;
        String s = line;
        int c = s.indexOf('#');
        if (c >= 0) s = s.substring(0, c);
        s = s.trim();
        if (s.isEmpty() || s.startsWith("!")) return null;
        if (s.startsWith("||")) s = s.substring(2);
        if (s.endsWith("^")) s = s.substring(0, s.length() - 1);
        String[] t = s.split("\\s+");
        String d;
        if (t.length == 1) d = t[0];
        else if (t.length == 2 && IP.matcher(t[0].toLowerCase(Locale.ROOT)).matches()) d = t[1];   // hosts file
        else return null;
        d = d.toLowerCase(Locale.ROOT);
        return DOMAIN.matcher(d).matches() && d.length() <= 253 ? d : null;
    }

    /** Adds the domain of {@code line} (if any) to {@code out}; duplicates collapse, the order is kept. */
    static boolean add(Set<String> out, String line) {
        String d = parseLine(line);
        return d != null && out.add(d);
    }

    /**
     * Writes the overrides JSON for {@code domains}. Every entry is already restricted to {@code [a-z0-9_.-]} by
     * {@link #parseLine}, so no JSON escaping is needed. An empty list gives no rule at all (Magic V2Ray would
     * reject a request without valid overrides).
     */
    static void write(Writer w, Set<String> domains) throws IOException {
        w.write("{\"routing\":{\"mode\":\"prepend\",\"rules\":[");
        if (!domains.isEmpty()) {
            w.write("{\"domain\":[");
            boolean first = true;
            for (String d : domains) {
                if (!first) w.write(',');
                first = false;
                w.write("\"domain:");       // Xray matcher: the domain and all its subdomains
                w.write(d);
                w.write('"');
            }
            w.write("],\"outboundTag\":\"block\",\"remarks\":\"" + REMARKS + "\"}");
        }
        w.write("]}}");
    }

    /** {@link #write} into a String (tests, small lists). */
    static String json(Set<String> domains) {
        StringWriter sw = new StringWriter();
        try {
            write(sw, domains);
        } catch (IOException e) {
            throw new IllegalStateException(e);     // a StringWriter does not fail
        }
        return sw.toString();
    }

    /** Convenience for tests: a new empty ordered set. */
    static Set<String> newSet() {
        return new LinkedHashSet<>();
    }
}
