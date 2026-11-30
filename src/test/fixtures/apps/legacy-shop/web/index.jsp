<%@ page contentType="text/html;charset=UTF-8" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ taglib prefix="fmt" uri="http://java.sun.com/jsp/jstl/fmt" %>
<%@ taglib prefix="t" tagdir="/WEB-INF/tags" %>
<%@ page import="javax.servlet.http.HttpSession" %>
<html>
<head><title>Legacy Shop</title></head>
<body>
<h1>Legacy Shop</h1>
<c:set var="items" value="${['apple', 'pear', 'plum']}"/>
<ul>
<c:forEach items="${items}" var="item"><li><c:out value="${item}"/></li></c:forEach>
</ul>
<p>Price: <fmt:formatNumber value="1234.5" type="number" minFractionDigits="2"/></p>
<t:greeting name="visitor"/>
<% HttpSession s = request.getSession(); %>
<p>session-ok=<%= s.getId() != null %></p>
</body>
</html>
