package io.github.tomcatupgrader.props;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class PropertiesFileTest {

    @Test
    void readsContinuationListsAndKeepsTheirLayoutOnChange() {
        String text = "a.list=\\\n    one.jar,\\\n    two.jar\nb = 1\n";
        PropertiesFile p = PropertiesFile.parse(text);
        assertEquals(Arrays.asList("one.jar", "two.jar"), PropertiesFile.listItems(p.get("a.list")));
        p.set("a.list", "one.jar,two.jar,three.jar");
        String out = p.render();
        assertTrue(out.startsWith("a.list=\\\none.jar,\\\ntwo.jar,\\\nthree.jar\n"), out);
        assertTrue(out.endsWith("b = 1\n"), out);
    }

    @Test
    void keepsTheSeparatorStyleOfAnExistingLine() {
        PropertiesFile p = PropertiesFile.parse("x.maxDays = 90\ny:2\n");
        p.set("x.maxDays", "30");
        p.set("y", "3");
        assertEquals("x.maxDays = 30\ny:3\n", p.render());
    }

    @Test
    void copiesUserPropertiesWithTheirComments() {
        PropertiesFile mine = PropertiesFile.parse("stock=1\n\n# Site settings\napp.env = prod\n");
        PropertiesFile out = PropertiesFile.parse("stock=1\n");
        out.appendFrom(mine, "app.env", true);
        assertEquals("stock=1\n\n# Site settings\napp.env = prod\n", out.render());
    }

    @Test
    void commentsOutInsteadOfDeleting() {
        PropertiesFile p = PropertiesFile.parse("old=1\n");
        p.commentOut("old", "replaced");
        assertEquals("# tomcat-upgrader: replaced\n#old=1\n", p.render());
    }
}
