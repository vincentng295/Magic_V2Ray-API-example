package com.example.magicv2raydeeplink;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Builds the {@code overrides} JSON of the "Magic Work Route" example (Magic V2Ray API level 4): a <b>custom
 * outbound</b> that this request defines itself, one routing rule that sends some domains to it, and the DNS servers
 * that resolve the outbound's own address.
 *
 * <pre>
 * { "traffic": { "dnsOutboundDomain": "localdns, https://one.one.one.one/dns-query, 1.1.1.1" },
 *   "routing": { "mode": "prepend",
 *                "outbounds": [ { "name": "work", "uri": "vless://...@work.example.com:443?...#Work" } ],
 *                "rules":     [ { "domain": ["geosite:google", "domain:github.com"], "outboundTag": "work",
 *                                 "remarks": "Magic Work Route" } ] } }
 * </pre>
 *
 * <ul>
 *   <li>{@code routing.outbounds} (level 4): extra nodes, <b>not</b> the node of the connection. Only routing rules can
 *       reach them, by {@code name}, next to the built-in {@code proxy} / {@code direct} / {@code block}. They live in
 *       a namespace of their own (never the user's nodes, never saved, gone with the session).</li>
 *   <li>{@code traffic.dnsOutboundDomain} (level 4): the DNS servers used <i>only</i> to resolve the address an
 *       outbound dials (the node's domain, a chain hop, this custom outbound), never an app's own queries.</li>
 * </ul>
 *
 * The rules below mirror what Magic V2Ray's {@code ExternalSession.sanitizeOverrides} and
 * {@code ExternalNodes.validCustomOutboundUri} accept, so a request that passes {@link #validName} and
 * {@link #validUri} is not silently dropped on the other side. Plain Java on purpose (no Android, no JSON library): the
 * host tests run it.
 */
final class CustomOutboundOverrides {

    /** Name of the outbound defined by this example, the {@code outboundTag} of its rule. */
    static final String NAME = "work";

    /** Label shown in Magic V2Ray's Routing tab. */
    static final String REMARKS = "Magic Work Route";

    /** Domains sent to the custom outbound (Xray matcher syntax, a JSON array: level 3 allows it). */
    static final String[] DOMAINS = {"geosite:google", "domain:github.com"};

    /**
     * DNS used to resolve the address of an outbound: {@code localdns} = the device's own resolvers first, then two
     * public ones. Same value as "DNS domain outbound" in Magic V2Ray's DNS settings, for this session only.
     */
    static final String DNS_OUTBOUND_DOMAIN = "localdns, https://one.one.one.one/dns-query, 1.1.1.1";

    /** {@code api.customOutbounds.max}: custom outbounds per request. */
    static final int MAX_OUTBOUNDS = 64;
    /** {@code api.customOutbounds.namePattern} is {@code ^[A-Za-z0-9_.-]{1,32}$}. */
    static final int MAX_NAME = 32;
    /** Longest {@code traffic.dnsOutboundDomain}. */
    static final int MAX_DNS = 2000;
    /** Longest node uri (a {@code chain://} may be much longer: 128 KB). */
    static final int MAX_URI = 8192;
    static final int MAX_CHAIN_URI = 128 * 1024;

    private static final Pattern NAME_RE = Pattern.compile("[A-Za-z0-9_.-]{1,32}");
    private static final Pattern URI_RE = Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*://\\S+");

    private CustomOutboundOverrides() {
    }

    /** 1 to 32 characters of {@code A-Z a-z 0-9 _ . -}, and not one of the reserved tags (any case). */
    static boolean validName(String name) {
        if (name == null || !NAME_RE.matcher(name).matches()) return false;
        String n = name.toLowerCase(Locale.ROOT);
        return !n.equals("proxy") && !n.equals("direct") && !n.equals("block");
    }

    /**
     * May {@code uri} define a custom outbound? A node uri ({@code vless://}, {@code trojan://}, {@code ss://} ...),
     * {@code freedom://localhost} or a {@code chain://} of node uris. Never {@code nodeid://} (alone or as a hop: a
     * custom outbound cannot refer to the user's nodes), never {@code policygroup://}.
     */
    static boolean validUri(String uri) {
        if (uri == null) return false;
        String u = uri.trim();
        String l = u.toLowerCase(Locale.ROOT);
        if (l.contains("nodeid://") || l.contains("nodeid%3a%2f%2f")) return false;
        if (l.startsWith("policygroup://") || l.startsWith("pgroup://")) return false;
        int max = l.startsWith("chain://") ? MAX_CHAIN_URI : MAX_URI;
        return u.length() <= max && URI_RE.matcher(u).matches();
    }

    /** True when {@code dns} fits {@code traffic.dnsOutboundDomain} (empty = leave the user's setting alone: send none). */
    static boolean validDns(String dns) {
        return dns != null && dns.length() <= MAX_DNS;
    }

    /**
     * The overrides JSON, or {@code null} when {@code name} / {@code uri} would be dropped by Magic V2Ray (then there
     * is nothing useful to send: a rule whose {@code outboundTag} is not defined is dropped too).
     *
     * @param name outbound name, see {@link #validName}
     * @param uri  node of the outbound, see {@link #validUri}
     * @param dns  {@code traffic.dnsOutboundDomain}, or null / empty to leave it out
     */
    static String json(String name, String uri, String dns) {
        if (!validName(name) || !validUri(uri)) return null;
        StringBuilder b = new StringBuilder(256 + uri.length());
        b.append('{');
        if (dns != null && !dns.trim().isEmpty() && validDns(dns)) {
            b.append("\"traffic\":{\"dnsOutboundDomain\":").append(quote(dns.trim())).append("},");
        }
        b.append("\"routing\":{\"mode\":\"prepend\",\"outbounds\":[{\"name\":").append(quote(name))
                .append(",\"uri\":").append(quote(uri.trim())).append("}],\"rules\":[{\"domain\":[");
        for (int i = 0; i < DOMAINS.length; i++) {
            if (i > 0) b.append(',');
            b.append(quote(DOMAINS[i]));
        }
        b.append("],\"outboundTag\":").append(quote(name)).append(",\"remarks\":").append(quote(REMARKS)).append("}]}}");
        return b.toString();
    }

    /** {@link #json} with this example's own name, domains and DNS. */
    static String json(String uri) {
        return json(NAME, uri, DNS_OUTBOUND_DOMAIN);
    }

    /** A JSON string literal: quotes, backslashes and control characters escaped (a node's {@code #remark} can hold anything). */
    static String quote(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /**
     * What to show for a uri in the log: the scheme only. The server address and the credentials of a custom outbound
     * are never logged (Magic V2Ray's own session log does the same).
     */
    static String describe(String uri) {
        if (uri == null) return "";
        int i = uri.indexOf("://");
        return i > 0 ? uri.substring(0, i + 3) + "..." : "...";
    }
}
