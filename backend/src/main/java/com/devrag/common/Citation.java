package com.devrag.common;

public record Citation(
        int id, String title, String section, String url, String snippet, double score) {}
