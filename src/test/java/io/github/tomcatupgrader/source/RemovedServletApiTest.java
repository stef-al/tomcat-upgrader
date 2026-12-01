package io.github.tomcatupgrader.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class RemovedServletApiTest {

    private static final String SERVLET = String.join("\n",
            "public class S extends HttpServlet {",
            "    private HttpSession cached;",
            "    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {",
            "        HttpSession s = req.getSession();",
            "        s.putValue(\"visits\", Integer.valueOf(1));",
            "        Object v = s.getValue(\"visits\");",
            "        this.cached.removeValue(\"x\");",
            "        req.getSession(false).getValue(\"y\");",
            "        String real = req.getRealPath(\"/\");",
            "        getServletContext().log(new Exception(\"legacy\"), \"legacy log call\");",
            "        getServletContext().log(\"already new\", new Exception());",
            "        resp.setStatus(200, \"OK\");",
            "        resp.setStatus(500, message());",
            "        Map.Entry<String, String> e = null;",
            "        e.getValue();",
            "        String[] names = s.getValueNames();",
            "    }",
            "}");

    @Test
    void fixesCallsOnReceiversOfKnownType() {
        RemovedServletApi.Result r = RemovedServletApi.fix(SERVLET);
        String t = r.text;
        assertTrue(t.contains("s.setAttribute(\"visits\", Integer.valueOf(1));"), t);
        assertTrue(t.contains("Object v = s.getAttribute(\"visits\");"), t);
        assertTrue(t.contains("this.cached.removeAttribute(\"x\");"), t);
        assertTrue(t.contains("req.getSession(false).getAttribute(\"y\");"), t);
        assertTrue(t.contains("String real = req.getServletContext().getRealPath(\"/\");"), t);
        assertTrue(t.contains("getServletContext().log(\"legacy log call\", new Exception(\"legacy\"));"), t);
        assertTrue(t.contains("getServletContext().log(\"already new\", new Exception());"), t);
        assertTrue(t.contains("resp.setStatus(200);"), t);
        // the message is computed by a call: left for a person
        assertTrue(t.contains("resp.setStatus(500, message());"), t);
        // unrelated getValue() calls and getValueNames() (different return type) stay
        assertTrue(t.contains("e.getValue();"), t);
        assertTrue(t.contains("s.getValueNames();"), t);
        assertEquals(6, r.changes.size(), r.changes.toString());
    }

    @Test
    void leavesFilesWithoutServletTypesAlone() {
        String text = "class A { void m(java.util.Map<String, Object> s) { s.getValue(\"x\"); log(e, \"x\"); } }";
        assertEquals(text, RemovedServletApi.fix(text).text);
    }

    @Test
    void splitsArgumentsWithNestedCallsAndStrings() {
        String call = "log(new Exception(\"a, b\"), \"msg (x)\" + n, f(1, 2));";
        List<String> args = new ArrayList<>();
        int close = RemovedServletApi.arguments(call, 3, args);
        assertEquals(call.length() - 2, close);
        assertEquals(List.of("new Exception(\"a, b\")", " \"msg (x)\" + n", " f(1, 2)"), args);
        assertEquals(-1, RemovedServletApi.arguments("log(a, // comment\n b)", 3, new ArrayList<>()));
    }
}
