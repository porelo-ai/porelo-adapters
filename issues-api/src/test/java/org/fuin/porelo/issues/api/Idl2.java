package org.fuin.porelo.issues.api;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The declarations of the version 2 interface description as the tests read them: each type, error
 * and method with its members and their types, so that a test holds the Java mapping to the wire
 * the description publishes.
 */
final class Idl2 {

    /** One member of a declaration. */
    record Member(String name, String type) {

        boolean optional() {
            return type.startsWith("?");
        }

        /**
         * The names of the enumeration this member's type is, or none when it is no enumeration.
         */
        Set<String> enumNames() {
            String rest = type;
            while (rest.startsWith("?") || rest.startsWith("[]")) {
                rest = rest.substring(rest.startsWith("?") ? 1 : 2);
            }
            if (!rest.startsWith("(") || rest.contains(":")) {
                return Set.of();
            }
            final Set<String> names = new LinkedHashSet<>();
            for (final String each : rest.substring(1, rest.length() - 1).split(",")) {
                names.add(each.strip());
            }
            return names;
        }
    }

    private final Map<String, List<Member>> declared = new LinkedHashMap<>();

    private Idl2() {}

    /** Reads the declarations of an interface description. */
    static Idl2 parse(final String idl) {
        final StringBuilder text = new StringBuilder();
        for (final String line : idl.split("\n")) {
            final int hash = line.indexOf('#');
            text.append(hash < 0 ? line : line.substring(0, hash)).append('\n');
        }
        final String source = text.toString();
        final Idl2 out = new Idl2();
        final Matcher types = Pattern.compile("(?m)^(type|error) (\\w+)\\s*\\(").matcher(source);
        while (types.find()) {
            final int open = types.end() - 1;
            out.declared.put(
                    types.group(1) + " " + types.group(2),
                    members(source.substring(open + 1, balanced(source, open))));
        }
        final Matcher methods = Pattern.compile("(?m)^method (\\w+)\\(").matcher(source);
        while (methods.find()) {
            final int open = methods.end() - 1;
            final int end = balanced(source, open);
            out.declared.put("in " + methods.group(1), members(source.substring(open + 1, end)));
            int at = end + 1;
            while (Character.isWhitespace(source.charAt(at))) {
                at++;
            }
            if (!source.startsWith("->", at)) {
                throw new IllegalStateException("method " + methods.group(1) + " has no answer");
            }
            at += 2;
            while (Character.isWhitespace(source.charAt(at))) {
                at++;
            }
            out.declared.put(
                    "out " + methods.group(1),
                    members(source.substring(at + 1, balanced(source, at))));
        }
        return out;
    }

    /**
     * The members of a declaration named {@code type X}, {@code error X}, {@code in X} or {@code
     * out X}.
     */
    List<Member> of(final String declaration) {
        final List<Member> members = declared.get(declaration);
        if (members == null) {
            throw new IllegalArgumentException("The description declares no " + declaration);
        }
        return members;
    }

    Set<String> names(final String declaration) {
        final Set<String> names = new LinkedHashSet<>();
        of(declaration).forEach(member -> names.add(member.name()));
        return names;
    }

    Set<String> required(final String declaration) {
        final Set<String> names = new LinkedHashSet<>();
        of(declaration).stream()
                .filter(member -> !member.optional())
                .forEach(member -> names.add(member.name()));
        return names;
    }

    Member member(final String declaration, final String name) {
        return of(declaration).stream()
                .filter(member -> member.name().equals(name))
                .findFirst()
                .orElseThrow(
                        () ->
                                new IllegalArgumentException(
                                        declaration + " declares no member " + name));
    }

    /** Every method the description declares. */
    Set<String> methods() {
        final Set<String> names = new LinkedHashSet<>();
        for (final String key : declared.keySet()) {
            if (key.startsWith("in ")) {
                names.add(key.substring(3));
            }
        }
        return names;
    }

    private static int balanced(final String source, final int open) {
        int depth = 0;
        for (int at = open; at < source.length(); at++) {
            final char each = source.charAt(at);
            if (each == '(' || each == '[') {
                depth++;
            } else if (each == ')' || each == ']') {
                depth--;
                if (depth == 0) {
                    return at;
                }
            }
        }
        throw new IllegalStateException("An unbalanced declaration");
    }

    private static List<Member> members(final String inner) {
        final List<Member> members = new ArrayList<>();
        int depth = 0;
        int from = 0;
        for (int at = 0; at <= inner.length(); at++) {
            final char each = at == inner.length() ? ',' : inner.charAt(at);
            if (each == '(' || each == '[') {
                depth++;
            } else if (each == ')' || each == ']') {
                depth--;
            } else if (each == ',' && depth == 0) {
                final String part = inner.substring(from, at).strip();
                from = at + 1;
                if (part.isEmpty()) {
                    continue;
                }
                final int colon = part.indexOf(':');
                members.add(
                        new Member(
                                part.substring(0, colon).strip(),
                                String.join(
                                                " ",
                                                Arrays.asList(
                                                        part.substring(colon + 1)
                                                                .strip()
                                                                .split("\\s+")))
                                        .replace("( ", "(")
                                        .replace(" )", ")")
                                        .replace(" ,", ",")
                                        .replace(", ", ",")));
            }
        }
        return members;
    }
}
