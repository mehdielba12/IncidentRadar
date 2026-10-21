package com.incidentradar.common.oncall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class OnCallRotationTest {

    private static final Instant ANCHOR = Instant.parse("2026-01-05T08:00:00Z");

    @Test
    void membersTakeTurnsFromTheAnchor() {
        assertThat(OnCallRotation.at(ANCHOR, 7, 3, ANCHOR).index()).isZero();
        assertThat(OnCallRotation.at(ANCHOR, 7, 3, ANCHOR.plus(Duration.ofDays(6)))
                        .index())
                .isZero();
        assertThat(OnCallRotation.at(ANCHOR, 7, 3, ANCHOR.plus(Duration.ofDays(7)))
                        .index())
                .isEqualTo(1);
        assertThat(OnCallRotation.at(ANCHOR, 7, 3, ANCHOR.plus(Duration.ofDays(21)))
                        .index())
                .isZero();
        var shift = OnCallRotation.at(ANCHOR, 7, 3, ANCHOR.plus(Duration.ofDays(15)));
        assertThat(shift.index()).isEqualTo(2);
        assertThat(shift.from()).isEqualTo(ANCHOR.plus(Duration.ofDays(14)));
        assertThat(shift.to()).isEqualTo(ANCHOR.plus(Duration.ofDays(21)));
    }

    @Test
    void theRotationAlsoRunsBeforeTheAnchor() {
        var shift = OnCallRotation.at(ANCHOR, 7, 3, ANCHOR.minus(Duration.ofHours(1)));
        assertThat(shift.index()).isEqualTo(2);
        assertThat(shift.to()).isEqualTo(ANCHOR);
    }

    @Test
    void upcomingShiftsFollowEachOther() {
        var shifts = OnCallRotation.upcoming(ANCHOR, 1, 2, ANCHOR.plus(Duration.ofHours(30)), 3);
        assertThat(shifts).extracting(OnCallRotation.Shift::index).containsExactly(1, 0, 1);
        assertThat(shifts.get(1).from()).isEqualTo(shifts.get(0).to());
        assertThatThrownBy(() -> OnCallRotation.at(ANCHOR, 7, 0, ANCHOR)).isInstanceOf(IllegalArgumentException.class);
    }
}
