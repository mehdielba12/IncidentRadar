package com.incidentradar.api.ingest;

import com.incidentradar.api.service.IngestionKeyCodec;
import com.incidentradar.common.service.IngestionKeyRepository;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class IngestionKeyAuthenticator {

    private final IngestionKeyRepository keys;

    public IngestionKeyAuthenticator(IngestionKeyRepository keys) {
        this.keys = keys;
    }

    /** Returns the principal if the key exists, is not revoked and belongs to an active service. */
    @Transactional(readOnly = true)
    public Optional<IngestionPrincipal> authenticate(String rawKey) {
        return IngestionKeyCodec.parse(rawKey)
                .flatMap(parsed -> keys.findByPrefix(parsed.prefix())
                        .filter(key -> IngestionKeyCodec.matches(parsed.fullKey(), key.getKeyHash()))
                        .filter(key -> !key.isRevoked() && key.getService().isActive())
                        .map(key -> new IngestionPrincipal(
                                key.getService().getId(), key.getService().getName(), key.getPrefix())));
    }
}
