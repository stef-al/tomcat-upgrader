package com.example.shop;

import java.io.IOException;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpServletResponse;

@WebFilter("/*")
public class AuditFilter implements Filter {

    @Override
    public void init(FilterConfig filterConfig) {
        filterConfig.getServletContext().log("AuditFilter ready");
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        ((HttpServletResponse) response).setHeader("X-Audit", "legacy-shop");
        chain.doFilter(request, response);
    }

    @Override
    public void destroy() {
    }
}
