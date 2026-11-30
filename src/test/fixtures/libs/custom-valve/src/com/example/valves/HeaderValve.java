package com.example.valves;

import java.io.IOException;

import javax.servlet.ServletException;

import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;

/** A site-specific valve configured in server.xml; compiled against the javax-based Tomcat 9 API. */
public class HeaderValve extends ValveBase {

    private String headerName = "X-Site";
    private String headerValue = "unknown";

    public HeaderValve() {
        super(true);
    }

    public String getHeaderName() {
        return headerName;
    }

    public void setHeaderName(String headerName) {
        this.headerName = headerName;
    }

    public String getHeaderValue() {
        return headerValue;
    }

    public void setHeaderValue(String headerValue) {
        this.headerValue = headerValue;
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        response.setHeader(headerName, headerValue);
        getNext().invoke(request, response);
    }
}
