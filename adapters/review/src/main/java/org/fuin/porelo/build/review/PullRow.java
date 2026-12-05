package org.fuin.porelo.build.review;

import org.fuin.porelo.build.api.PullRequestOpening;

/**
 * One pull request of a list.
 *
 * @param url The pull request's web address.
 * @param number Its number in the repository.
 * @param title Its title.
 * @param head The head commit's id.
 * @param state Its state.
 * @param opening Who opened it, from where, into what and when.
 */
public record PullRow(
        String url,
        long number,
        String title,
        String head,
        PullState state,
        PullRequestOpening opening) {}
