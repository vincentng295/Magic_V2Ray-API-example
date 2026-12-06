package com.example.magicv2raydeeplink;

/**
 * Host-side checks of CustomOutboundOverrides (plain JDK, no JSON library): the names and uris Magic V2Ray's level 4
 * accepts (and the ones it drops), and the exact shape of the overrides JSON.
 */
public class CustomOutboundOverridesTest {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "ok    " : "FAIL  ") + what);
        if (!ok) failures++;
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

    public static void main(String[] args) {
        // ---- names: ^[A-Za-z0-9_.-]{1,32}$, proxy / direct / block reserved in any case
        check(CustomOutboundOverrides.validName("work"), "name: work");
        check(CustomOutboundOverrides.validName("a.b_c-9"), "name: letters, digits, . _ -");
        check(CustomOutboundOverrides.validName("x".repeat(32)), "name: 32 characters is the maximum");
        check(!CustomOutboundOverrides.validName("x".repeat(33)), "name: 33 characters is too long");
        check(!CustomOutboundOverrides.validName(""), "name: empty");
        check(!CustomOutboundOverrides.validName(null), "name: null");
        check(!CustomOutboundOverrides.validName("my work"), "name: no space");
        check(!CustomOutboundOverrides.validName("a/b"), "name: no slash");
        check(!CustomOutboundOverrides.validName("proxy") && !CustomOutboundOverrides.validName("Direct")
                && !CustomOutboundOverrides.validName("BLOCK"), "name: proxy / direct / block are reserved (any case)");

        // ---- uris
        check(CustomOutboundOverrides.validUri("vless://uuid@work.example.com:443?security=reality#Work"), "uri: a node link");
        check(CustomOutboundOverrides.validUri("freedom://localhost"), "uri: freedom://localhost");
        check(CustomOutboundOverrides.validUri("chain://localhost/?hopList=%5B%22vless%3A%2F%2Fa%40b%3A1%22%5D"), "uri: a chain of node links");
        check(!CustomOutboundOverrides.validUri("nodeid://3f9c2a"), "uri: nodeid:// is refused (not the user's nodes)");
        check(!CustomOutboundOverrides.validUri("NodeId://3f9c2a"), "uri: nodeid:// in any case");
        check(!CustomOutboundOverrides.validUri("chain://localhost/?hopList=%5B%22nodeid%3A%2F%2F3f9c2a%22%5D"), "uri: nodeid:// as a hop of a chain is refused");
        check(!CustomOutboundOverrides.validUri("policygroup://localhost/?type=random&members=%5B%5D"), "uri: policygroup:// is refused");
        check(!CustomOutboundOverrides.validUri("not a uri"), "uri: not a uri");
        check(!CustomOutboundOverrides.validUri(""), "uri: empty");
        check(!CustomOutboundOverrides.validUri(null), "uri: null");
        check(!CustomOutboundOverrides.validUri("vless://" + "a".repeat(CustomOutboundOverrides.MAX_URI)), "uri: over 8192 characters");

        // ---- the JSON
        String uri = "vless://uuid@work.example.com:443?security=reality#Work";
        String j = CustomOutboundOverrides.json(uri);
        check(j != null && balanced(j), "JSON is balanced");
        check(j.contains("\"outbounds\":[{\"name\":\"work\",\"uri\":\"" + uri + "\"}]"), "the outbound is defined with its name and uri");
        check(j.contains("\"outboundTag\":\"work\""), "the rule targets the outbound by its name");
        check(j.contains("\"mode\":\"prepend\""), "rules go in front of the user's rules");
        check(j.contains("\"domain\":[\"geosite:google\",\"domain:github.com\"]"), "domain is a JSON array (level 3)");
        check(j.contains("\"traffic\":{\"dnsOutboundDomain\":\"localdns, https://one.one.one.one/dns-query, 1.1.1.1\"}"), "dnsOutboundDomain is set");
        check(!j.contains("\"hijackDns\"") && !j.contains("\"hosts\"") && !j.contains("\"exclude\""), "nothing else is overridden");
        check(j.length() < 256 * 1024, "far below Magic V2Ray's 256 KB limit");

        // The rule's tag must be defined in the same request, or Magic V2Ray drops the rule.
        int tag = j.indexOf("\"outboundTag\":\"") + 15;
        String used = j.substring(tag, j.indexOf('"', tag));
        check(j.contains("\"name\":\"" + used + "\""), "the outboundTag of the rule is the name of a defined outbound");

        // ---- no dns / escaping / refusing
        String noDns = CustomOutboundOverrides.json("work", uri, "  ");
        check(noDns != null && !noDns.contains("\"traffic\"") && balanced(noDns), "empty dns: the traffic section is left out");
        String tricky = "trojan://pa\"ss\\word@h.example.com:443#a\"b";
        String jt = CustomOutboundOverrides.json("work", tricky, null);
        check(jt != null && balanced(jt), "quotes and backslashes in the uri keep the JSON balanced");
        check(jt.contains("pa\\\"ss\\\\word") && jt.contains("#a\\\"b"), "and are escaped");
        check(!CustomOutboundOverrides.validUri("vless://a@b:1#x\ny"), "uri: whitespace / newline is refused (as Magic V2Ray does)");
        check(CustomOutboundOverrides.json("proxy", uri, null) == null, "a reserved name gives no JSON");
        check(CustomOutboundOverrides.json("work", "nodeid://abc", null) == null, "a nodeid:// uri gives no JSON");
        check(CustomOutboundOverrides.validDns("x".repeat(2000)) && !CustomOutboundOverrides.validDns("x".repeat(2001)), "dns: 2000 characters at most");

        // ---- logs never show the server
        check(CustomOutboundOverrides.describe(uri).equals("vless://..."), "describe(): scheme only");
        check(!CustomOutboundOverrides.describe(uri).contains("work.example.com"), "describe(): no server address");

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("all checks passed");
    }
}
