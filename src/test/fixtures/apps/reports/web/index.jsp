<%@ page contentType="text/html;charset=UTF-8" import="javax.naming.InitialContext,javax.sql.DataSource" %>
<jsp:useBean id="report" class="com.example.reports.ReportBean" scope="request"/>
<html><body>
<h1><jsp:getProperty name="report" property="title"/></h1>
<%
    DataSource ds = (DataSource) new InitialContext().lookup("java:comp/env/jdbc/AppDB");
    out.println("<p>datasource=" + (ds != null) + "</p>");
    javax.servlet.ServletContext app = getServletConfig().getServletContext();
    out.println("<p>context=" + app.getContextPath() + "</p>");
%>
</body></html>
