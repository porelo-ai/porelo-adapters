package org.fuin.porelo.issues.api.model;

/**
 * An issue a command names: one that stands, or one the same batch creates. So a new issue is given
 * its fields, its parent and its blockers by the same commands an old one is.
 */
public sealed interface IssueId permits IssueRef, LocalId {}
