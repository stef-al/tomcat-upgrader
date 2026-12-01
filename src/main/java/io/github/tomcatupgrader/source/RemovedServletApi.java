package io.github.tomcatupgrader.source;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Source fixes for Servlet API methods removed in Servlet 6.0 (Tomcat 10.1). Text-based, so a call is only changed
 * where its receiver is known to have the right type: a variable, field or parameter declared with that type in the
 * same file, or a {@code getSession()} / {@code getServletContext()} call.
 */
final class RemovedServletApi {

    private static final String SESSION_TYPES = "HttpSession";
    private static final String REQUEST_TYPES = "HttpServletRequest|ServletRequest|HttpServletRequestWrapper"
            + "|ServletRequestWrapper";
    private static final String RESPONSE_TYPES = "HttpServletResponse|ServletResponse|HttpServletResponseWrapper"
            + "|ServletResponseWrapper";
    private static final String CONTEXT_TYPES = "ServletContext";

    private static final Map<String, String> SESSION_RENAMES = new LinkedHashMap<>();

    static {
        SESSION_RENAMES.put("putValue", "setAttribute");
        SESSION_RENAMES.put("getValue", "getAttribute");
        SESSION_RENAMES.put("removeValue", "removeAttribute");
    }

    private RemovedServletApi() {
    }

    /** The result of {@link #fix}: the new text and a description per kind of change with its count. */
    static final class Result {
        final String text;
        final Map<String, Integer> changes;

        Result(String text, Map<String, Integer> changes) {
            this.text = text;
            this.changes = changes;
        }
    }

    static Result fix(String text) {
        Map<String, Integer> changes = new LinkedHashMap<>();
        String out = text;

        String session = receiver(declared(out, SESSION_TYPES, true), "getSession\\s*\\(\\s*(?:true|false)?\\s*\\)");
        if (session != null) {
            for (Map.Entry<String, String> r : SESSION_RENAMES.entrySet()) {
                Matcher m = Pattern.compile("(" + session + "\\s*\\.\\s*)" + r.getKey() + "(\\s*\\()").matcher(out);
                int n = 0;
                StringBuilder sb = new StringBuilder();
                while (m.find()) {
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + r.getValue() + m.group(2)));
                    n++;
                }
                m.appendTail(sb);
                if (n > 0) {
                    out = sb.toString();
                    changes.merge("HttpSession." + r.getKey() + "(...) -> " + r.getValue() + "(...)", n,
                            Integer::sum);
                }
            }
        }

        String request = receiver(declared(out, REQUEST_TYPES, false), null);
        if (request != null) {
            Matcher m = Pattern.compile("(" + request + "\\s*\\.\\s*)getRealPath(\\s*\\()").matcher(out);
            int n = 0;
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + "getServletContext().getRealPath"
                        + m.group(2)));
                n++;
            }
            m.appendTail(sb);
            if (n > 0) {
                out = sb.toString();
                changes.merge("ServletRequest.getRealPath(path) -> getServletContext().getRealPath(path)", n,
                        Integer::sum);
            }
        }

        String context = receiver(declared(out, CONTEXT_TYPES, false), "getServletContext\\s*\\(\\s*\\)");
        if (context != null) {
            // ServletContext.log(Exception, String) -> log(String, Throwable)
            out = rewriteCalls(out, context, "log", changes, "ServletContext.log(Exception, String) -> "
                    + "log(String, Throwable)", args -> args.size() == 2 && isStringExpression(args.get(1))
                            && !isStringExpression(args.get(0)) ? args.get(1).trim() + ", " + args.get(0).trim()
                                    : null);
        }

        String response = receiver(declared(out, RESPONSE_TYPES, false), null);
        if (response != null) {
            // the message of setStatus(int, String) has not been sent since Tomcat 8.5: dropping it keeps the
            // behaviour, unless computing it has side effects
            out = rewriteCalls(out, response, "setStatus", changes, "HttpServletResponse.setStatus(int, String) -> "
                    + "setStatus(int)", args -> args.size() == 2 && !args.get(1).contains("(") ? args.get(0).trim()
                            : null);
        }
        return new Result(out, changes);
    }

    /** Names declared with one of {@code types}: variables, fields and parameters (and {@code var x = ...getSession(}). */
    static Set<String> declared(String text, String types, boolean session) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = Pattern.compile("\\b(?:" + types + ")\\s+(\\w+)\\s*(?=[=;,)])").matcher(text);
        while (m.find()) {
            names.add(m.group(1));
        }
        if (session) {
            Matcher v = Pattern.compile("\\bvar\\s+(\\w+)\\s*=\\s*[\\w.]*getSession\\s*\\(").matcher(text);
            while (v.find()) {
                names.add(v.group(1));
            }
        }
        return names;
    }

    /** A regex for a receiver: one of {@code names} (optionally {@code this.}) or the {@code chain} call. */
    private static String receiver(Set<String> names, String chain) {
        List<String> alternatives = new ArrayList<>();
        if (!names.isEmpty()) {
            alternatives.add("(?<![\\w.])(?:this\\s*\\.\\s*)?(?:" + names.stream().map(Pattern::quote)
                    .collect(Collectors.joining("|")) + ")(?!\\w)");
        }
        if (chain != null) {
            alternatives.add(chain);
        }
        return alternatives.isEmpty() ? null : "(?:" + String.join("|", alternatives) + ")";
    }

    private interface ArgsRewrite {
        /** The new argument list, or null to leave the call alone. */
        String apply(List<String> args);
    }

    private static String rewriteCalls(String text, String receiver, String method, Map<String, Integer> changes,
            String description, ArgsRewrite rewrite) {
        Matcher m = Pattern.compile(receiver + "\\s*\\.\\s*" + method + "\\s*\\(").matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        int n = 0;
        while (m.find()) {
            int open = m.end() - 1;
            List<String> args = new ArrayList<>();
            int close = arguments(text, open, args);
            if (close < 0 || m.start() < last) {
                continue;
            }
            String replaced = rewrite.apply(args);
            if (replaced == null) {
                continue;
            }
            sb.append(text, last, open + 1).append(replaced).append(')');
            last = close + 1;
            n++;
        }
        if (n == 0) {
            return text;
        }
        sb.append(text.substring(last));
        changes.merge(description, n, Integer::sum);
        return sb.toString();
    }

    /**
     * Splits the arguments of the call whose '(' is at {@code open} into {@code args}; returns the index of the
     * closing ')' or -1 when the call cannot be read safely (unbalanced, comments or text blocks inside).
     */
    static int arguments(String text, int open, List<String> args) {
        int depth = 0;
        int start = open + 1;
        for (int i = open + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                if (text.startsWith("\"\"\"", i)) {
                    return -1;
                }
                int j = i + 1;
                while (j < text.length() && text.charAt(j) != c) {
                    if (text.charAt(j) == '\\') {
                        j++;
                    } else if (text.charAt(j) == '\n') {
                        return -1;
                    }
                    j++;
                }
                if (j >= text.length()) {
                    return -1;
                }
                i = j;
            } else if (c == '/' && i + 1 < text.length() && (text.charAt(i + 1) == '/' || text.charAt(i + 1) == '*')) {
                return -1;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) {
                    if (c != ')') {
                        return -1;
                    }
                    String a = text.substring(start, i);
                    if (!a.isBlank() || !args.isEmpty()) {
                        args.add(a);
                    }
                    return i;
                }
                depth--;
            } else if (c == ',' && depth == 0) {
                args.add(text.substring(start, i));
                start = i + 1;
            } else if (c == ';') {
                return -1;
            }
        }
        return -1;
    }

    /** True for a string literal, or a concatenation that starts with one. */
    private static boolean isStringExpression(String arg) {
        return arg.trim().startsWith("\"");
    }
}
