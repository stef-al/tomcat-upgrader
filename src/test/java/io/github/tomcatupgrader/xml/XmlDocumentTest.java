package io.github.tomcatupgrader.xml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class XmlDocumentTest {

    private static final String SERVER = "<?xml version=\"1.0\"?>\n"
            + "<!-- keep me -->\n"
            + "<Server port=\"8005\">\n"
            + "    <Service name=\"Catalina\">\n"
            + "        <Connector port=\"8080\"\n"
            + "                   protocol=\"HTTP/1.1\"\n"
            + "                   connectionTimeout=\"20000\" />\n"
            + "    </Service>\n"
            + "</Server>\n";

    @Test
    void untouchedDocumentRendersByteForByte() {
        assertEquals(SERVER, XmlDocument.parse(SERVER).render());
    }

    @Test
    void attributeEditsKeepLayoutAndPutNewAttributesOnTheirOwnLines() {
        XmlDocument d = XmlDocument.parse(SERVER);
        XmlElement c = d.root().descendants("Connector").get(0);
        d.setAttr(c, "connectionTimeout", "30000");
        d.setAttr(c, "maxPartCount", "50");
        String out = d.render();
        assertTrue(out.contains("connectionTimeout=\"30000\""), out);
        assertTrue(out.contains("\n                   maxPartCount=\"50\" />"), out);
        assertTrue(out.contains("<!-- keep me -->"));
    }

    @Test
    void removedElementsBecomeComments() {
        XmlDocument d = XmlDocument.parse(SERVER).keepRemovedAsComments(true);
        d.remove(d.root().descendants("Connector").get(0), "gone");
        String out = d.render();
        assertTrue(out.contains("<!-- tomcat-upgrader: gone"), out);
        XmlDocument again = XmlDocument.parse(out);
        assertTrue(again.root().descendants("Connector").isEmpty(), "the connector must be inside a comment");
    }

    @Test
    void generatedChildrenFollowTheDocumentIndentation() {
        XmlDocument d = XmlDocument.parse(SERVER);
        XmlElement service = d.root().child("Service");
        d.appendChild(service, "<Engine name=\"Catalina\">\n\t<Host name=\"localhost\" />\n</Engine>");
        String out = d.render();
        assertTrue(out.contains("\n        <Engine name=\"Catalina\">\n            <Host name=\"localhost\" />\n"
                + "        </Engine>\n"), out);
    }

    @Test
    void selfClosingElementsAreExpandedForChildren() {
        XmlDocument d = XmlDocument.parse(SERVER);
        XmlElement c = d.root().descendants("Connector").get(0);
        d.appendChild(c, "<SSLHostConfig />");
        String out = d.render();
        assertTrue(out.contains("<SSLHostConfig />"), out);
        assertTrue(out.contains("</Connector>"), out);
        XmlDocument.parse(out); // still well-formed
    }
}
