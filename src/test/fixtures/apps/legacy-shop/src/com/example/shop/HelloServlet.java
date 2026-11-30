package com.example.shop;

import java.io.IOException;
import java.io.PrintWriter;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/** Plain servlet; must keep working after conversion. */
@WebServlet(urlPatterns = "/hello", loadOnStartup = 1)
public class HelloServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        resp.setContentType("text/plain;charset=UTF-8");
        PrintWriter w = resp.getWriter();
        w.println("Hello from legacy-shop");
        w.println("servlet-api=" + getServletContext().getMajorVersion() + "." + getServletContext().getMinorVersion());
        w.println("server=" + getServletContext().getServerInfo());
        w.println("app.env=" + System.getProperty("app.env"));
        w.println("currency=" + getServletContext().getInitParameter("shop.currency"));
    }
}
