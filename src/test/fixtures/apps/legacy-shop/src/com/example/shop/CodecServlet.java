package com.example.shop;

import java.io.IOException;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.catalina.util.ServerInfo;

import com.example.util.LegacyCodec;

/** Uses Tomcat internals: ServerInfo (still present) and, through lib/legacy-codec.jar, the codec Base64 class. */
public class CodecServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("text/plain");
        String value = req.getParameter("v") == null ? "tomcat" : req.getParameter("v");
        resp.getWriter().println(ServerInfo.getServerNumber() + " " + LegacyCodec.encode(value));
    }
}
