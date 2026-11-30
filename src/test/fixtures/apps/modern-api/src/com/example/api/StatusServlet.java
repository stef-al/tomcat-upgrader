package com.example.api;

import java.io.IOException;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.PushBuilder;

/** Jakarta EE 10 application. Uses the push API, deprecated in Servlet 6.0 and a no-op in Tomcat 11. */
@WebServlet("/status")
public class StatusServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        @SuppressWarnings("deprecation")
        PushBuilder pb = req.newPushBuilder();
        if (pb != null) {
            pb.path("style.css").push();
        }
        resp.setContentType("application/json");
        resp.getWriter().println("{\"status\":\"UP\",\"servlet\":\"" + getServletContext().getMajorVersion() + "."
                + getServletContext().getMinorVersion() + "\"}");
    }
}
