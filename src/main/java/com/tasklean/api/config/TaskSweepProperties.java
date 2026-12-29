package com.tasklean.api.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * How the missed-round sweep behaves. Separate from the schedule arithmetic so the policy — how
 * long a chore may be recorded late, and how much catching up one run will do — is configuration
 * rather than code.
 */
@Configuration
@ConfigurationProperties(prefix = "tasks.sweep")
@Getter
@Setter
public class TaskSweepProperties {

    /**
     * How long a round is left alone after its due moment before being written off. Due times sit
     * on a half-hour grid and the sweep runs on the same one, so at the default the write-off lands
     * exactly on time.
     *
     * <p><strong>It must stay at or above one sweep step.</strong> Below that, the push saying a
     * task is due now and the push saying it was missed would land in the same run.
     *
     * <p>It delays the write-off, it does not decide whether a late round can be recorded: the
     * anchor stays parked on a written-off round and a late completion reuses that very row. What
     * raising it buys is a window in which the round is still outstanding rather than missed.
     */
    private Duration grace = Duration.ofMinutes(30);

    /** How many tasks one run will look at. Each is swept in its own transaction. */
    private int batch = 100;

    /**
     * The most rounds one run will write off for a single task. A chore neglected for longer catches
     * up over successive runs rather than writing an unbounded number of rows in one transaction.
     */
    private int maxRoundsPerTask = 30;
}
