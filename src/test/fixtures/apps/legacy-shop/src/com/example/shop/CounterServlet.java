package com.example.shop;

import java.io.IOException;

import javax.servlet.SingleThreadModel;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/** Implements SingleThreadModel, which Servlet 6.0 removed: the class cannot load on Tomcat 10.1+. */
@SuppressWarnings("deprecation")
public class CounterServlet extends HttpServlet implements SingleThreadModel {

    private static final long serialVersionUID = 1L;
    private int count;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        count++;
        resp.setContentType("text/plain");
        resp.getWriter().println("count=" + count);
    }
}
