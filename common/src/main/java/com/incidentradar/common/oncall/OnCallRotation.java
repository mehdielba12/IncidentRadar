package com.incidentradar.common.oncall;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Who is on call: members take turns in their order, each for {@code rotationDays}, counting from the anchor (the
 * start of the first shift). Before the anchor the rotation runs backwards the same way, so any instant has
 * someone on call.
 */
public final class OnCallRotation {

    /** One turn: {@code members.get(index)} is on call from {@code from} until {@code to}. */
    public record Shift(int index, Instant from, Instant to) {}

    private OnCallRotation() {}

    public static Shift at(Instant anchor, int rotationDays, int members, Instant at) {
        if (members <= 0) {
            throw new IllegalArgumentException("The rotation has no member");
        }
        Duration length = Duration.ofDays(rotationDays);
        long shift = Math.floorDiv(Duration.between(anchor, at).toMillis(), length.toMillis());
        Instant from = anchor.plus(length.multipliedBy(shift));
        return new Shift((int) Math.floorMod(shift, (long) members), from, from.plus(length));
    }

    /** The current shift and the following ones. */
    public static List<Shift> upcoming(Instant anchor, int rotationDays, int members, Instant at, int count) {
        var shifts = new ArrayList<Shift>();
        Shift shift = at(anchor, rotationDays, members, at);
        for (int i = 0; i < count; i++) {
            shifts.add(shift);
            shift = at(anchor, rotationDays, members, shift.to());
        }
        return shifts;
    }
}
