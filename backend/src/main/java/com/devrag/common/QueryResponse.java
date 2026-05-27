package com.devrag.common;

import java.util.List;

public record QueryResponse(
        String queryId, String answer, List<Citation> citations, ResponseMetadata metadata) {}
