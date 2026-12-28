package com.bookshelf.domain.model;

/**
 * A reading goal with how it is going.
 *
 * @param percentage 0-100, never more
 * @param paceDelta books ahead (or, if negative, behind) of where an even pace would be today; for
 *     other years than the current one, ahead of the full target
 */
public record GoalProgress(ReadingGoal goal, int progress, int percentage, boolean onPace, int paceDelta) {}
