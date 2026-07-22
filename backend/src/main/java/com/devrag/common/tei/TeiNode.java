package com.devrag.common.tei;

/**
 * A materialized play element in document order: a {@link TeiSpeech} or a standalone {@link
 * TeiStage}.
 */
public sealed interface TeiNode permits TeiSpeech, TeiStage {}
