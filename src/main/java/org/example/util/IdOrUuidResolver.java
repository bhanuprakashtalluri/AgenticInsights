package org.example.util;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

public final class IdOrUuidResolver {
    private IdOrUuidResolver() {}

    public static <T> Optional<T> resolve(Long id,
                                          UUID uuid,
                                          Function<Long, Optional<T>> byId,
                                          Function<UUID, Optional<T>> byUuid) {
        if (id != null) return byId.apply(id);
        if (uuid != null) return byUuid.apply(uuid);
        return Optional.empty();
    }
}

