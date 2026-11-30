package com.example.reports;

import java.io.Serializable;

public class ReportBean implements Serializable {

    private static final long serialVersionUID = 1L;
    private String title = "Quarterly report";

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }
}
