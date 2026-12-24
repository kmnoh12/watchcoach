package dev.kyungmin.watchcoach.phone

/**
 * A workout and reference capture cannot claim the watch concurrently.
 *
 * Lock order: [WorkoutRuntimeLock.monitor] (workout state, [SessionStore], ending a workout) comes first,
 * then [PhoneCommandOutbox]'s own lock. Never wait for the monitor while holding the outbox.
 */
internal object WorkoutRuntimeLock { val monitor = Any() }
