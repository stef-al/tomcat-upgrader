package com.example.shop;

import java.io.IOException;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

/**
 * Uses methods that Servlet 6.0 (Tomcat 10.1) removed. The class still loads after conversion; the calls fail only when
 * {@code ?run=1} is requested, which is what the upgrader must report.
 */
@SuppressWarnings("deprecation")
public class LegacyApiServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("text/plain");
        if (req.getParameter("run") == null) {
            resp.getWriter().println("legacy endpoint alive");
            return;
        }
        boolean fromUrl = req.isRequestedSessionIdFromUrl();
        String url = resp.encodeUrl("/legacy-shop/hello");
        String redirect = resp.encodeRedirectUrl("/legacy-shop/");
        HttpSession s = req.getSession();
        s.putValue("visits", Integer.valueOf(1));
        Object v = s.getValue("visits");
        String real = req.getRealPath("/");
        getServletContext().log(new Exception("legacy"), "legacy log call");
        resp.setStatus(200, "OK");
        resp.getWriter().println(fromUrl + " " + url + " " + redirect + " " + v + " " + real);
    }
}
