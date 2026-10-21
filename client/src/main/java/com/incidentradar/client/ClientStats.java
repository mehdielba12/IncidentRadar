package com.incidentradar.client;

/**
 * Counters exposed by the client.
 *
 * @param sent            events accepted by the server (including duplicates it ignored)
 * @param droppedBufferFull events discarded because the buffer was full
 * @param droppedAfterRetries events discarded after the last retry failed
 * @param rejected        events the server refused as invalid, or refused because of the key
 * @param buffered        events currently waiting to be sent
 */
public record ClientStats(long sent, long droppedBufferFull, long droppedAfterRetries, long rejected, int buffered) {

    public long lost() {
        return droppedBufferFull + droppedAfterRetries + rejected;
    }
}
