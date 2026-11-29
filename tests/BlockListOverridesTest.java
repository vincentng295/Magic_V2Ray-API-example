package com.example.magicv2raydeeplink;

import java.io.IOException;
import java.io.Writer;
import java.util.Set;

/**
 * Host-side check of BlockListOverrides (plain JDK, no JSON library): the line parser, the JSON shape Magic V2Ray
 * accepts (one prepended rule, outboundTag block, domain as an array) and that a big list really needs the file
 * ({@code overridesUri}) instead of the 256 KB text extra.
 */
public class BlockListOverridesTest {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "ok    " : "FAIL  ") + what);
        if (!ok) failures++;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /** Brackets and braces balance, outside strings. */
    private static boolean balanced(String s) {
        StringBuilder stack = new StringBuilder();
        boolean str = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                if (c == '\\') i++;
                else if (c == '"') str = false;
            } else if (c == '"') str = true;
            else if (c == '{' || c == '[') stack.append(c);
            else if (c == '}' || c == ']') {
                if (stack.length() == 0) return false;
                char o = stack.charAt(stack.length() - 1);
                if ((c == '}') != (o == '{')) return false;
                stack.setLength(stack.length() - 1);
            }
        }
        return !str && stack.length() == 0;
    }

    /** A Writer that only counts characters (a 20 MB list must not need 20 MB of memory in the test). */
    private static final class CountingWriter extends Writer {
        long chars;

        @Override public void write(char[] b, int off, int len) {
            chars += len;
        }

        @Override public void flush() {
        }

        @Override public void close() throws IOException {
        }
    }

    public static void main(String[] args) throws IOException {
        // ---- parseLine
        check(eq(BlockListOverrides.parseLine("0.0.0.0 Ads.Example.com"), "ads.example.com"), "hosts line (0.0.0.0), lower-cased");
        check(eq(BlockListOverrides.parseLine("127.0.0.1\ttracker.example.org  # note"), "tracker.example.org"), "hosts line with tab and comment");
        check(eq(BlockListOverrides.parseLine("ads.example.com"), "ads.example.com"), "plain domain");
        check(eq(BlockListOverrides.parseLine("||ads.example.com^"), "ads.example.com"), "adblock style ||domain^");
        check(BlockListOverrides.parseLine("# only a comment") == null, "comment line ignored");
        check(BlockListOverrides.parseLine("! adblock comment") == null, "! comment ignored");
        check(BlockListOverrides.parseLine("   ") == null, "blank line ignored");
        check(BlockListOverrides.parseLine("localhost") == null, "no dot: not a domain");
        check(BlockListOverrides.parseLine("0.0.0.0 0.0.0.0") == null, "an IP is not a domain to block");
        check(BlockListOverrides.parseLine("bad\"quote.example.com") == null, "quote rejected (JSON safety)");
        check(BlockListOverrides.parseLine("a b c") == null, "three tokens rejected");
        check(BlockListOverrides.parseLine("0.0.0.0 192.168.1.1") == null, "IPv4 address is not a domain");
        check(eq(BlockListOverrides.parseLine("0.0.0.0 xn--80ak6aa92e.com"), "xn--80ak6aa92e.com"), "punycode domain accepted");

        // ---- dedupe and order
        Set<String> s = BlockListOverrides.newSet();
        BlockListOverrides.add(s, "0.0.0.0 b.com");
        BlockListOverrides.add(s, "a.com");
        boolean dup = BlockListOverrides.add(s, "||B.com^");
        check(!dup && s.size() == 2, "duplicates collapse");
        check(s.iterator().next().equals("b.com"), "first seen order kept");

        // ---- JSON shape
        String j = BlockListOverrides.json(s);
        check(balanced(j), "JSON is balanced");
        check(j.equals("{\"routing\":{\"mode\":\"prepend\",\"rules\":[{\"domain\":[\"domain:b.com\",\"domain:a.com\"],"
                + "\"outboundTag\":\"block\",\"remarks\":\"Magic AdBlock\"}]}}"), "exact JSON: one prepended block rule, domain as an array");
        check(!j.contains("\"traffic\"") && !j.contains("\"hosts\"") && !j.contains("\"network\""), "no other section");
        String empty = BlockListOverrides.json(BlockListOverrides.newSet());
        check(balanced(empty) && !empty.contains("outboundTag"), "empty list: no rule at all");

        // ---- why a file: 60,000 domains
        Set<String> big = BlockListOverrides.newSet();
        for (int i = 0; i < 60_000; i++) BlockListOverrides.add(big, "0.0.0.0 ad" + i + ".tracker" + (i % 97) + ".example.net");
        check(big.size() == 60_000, "60,000 distinct domains parsed");
        CountingWriter cw = new CountingWriter();
        BlockListOverrides.write(cw, big);
        check(cw.chars > BlockListOverrides.LEVEL2_EXTRA_BYTES, "60,000 domains are over the 256 KB of the text extra (" + cw.chars / 1024 + " KB): needs overridesUri");
        check(cw.chars < BlockListOverrides.MAX_FILE_BYTES, "but far below the 64 MB of overridesUri");

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("all checks passed");
    }
}
