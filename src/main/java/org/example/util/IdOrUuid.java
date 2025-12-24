package org.example.util;

import java.util.UUID;

public class IdOrUuid {
    public final Long id;
    public final UUID uuid;
    private IdOrUuid(Long id, UUID uuid) {
        this.id = id; this.uuid = uuid;
    }
    public static IdOrUuid ofId(Long id) { return new IdOrUuid(id, null); }
    public static IdOrUuid ofUuid(UUID uuid) { return new IdOrUuid(null, uuid); }
    public boolean hasId() { return id != null; }
    public boolean hasUuid() { return uuid != null; }
}

