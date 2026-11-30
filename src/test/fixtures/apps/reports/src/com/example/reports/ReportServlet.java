package com.example.reports;

import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import javax.annotation.Resource;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.sql.DataSource;

/** Uses resource injection (javax.annotation) and the global JDBC pool from conf/context.xml. */
@WebServlet("/db")
public class ReportServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    @Resource(name = "jdbc/AppDB")
    private DataSource ds;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("text/plain");
        try (Connection c = ds.getConnection(); Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("VALUES (1)")) {
            rs.next();
            resp.getWriter().println("db ok " + rs.getInt(1));
        } catch (SQLException e) {
            resp.setStatus(500);
            resp.getWriter().println("db error " + e);
        }
    }
}
