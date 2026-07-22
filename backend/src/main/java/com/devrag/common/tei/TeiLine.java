package com.devrag.common.tei;

/**
 * One FTLN-anchored line within a speech: {@code offset} into the stripped speech body where the
 * line begins, and its {@code locator} ({@code act.scene.line}, e.g. {@code "3.1.64"}).
 */
public record TeiLine(int offset, String locator) {}
