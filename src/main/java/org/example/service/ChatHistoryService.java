package org.example.service;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ChatHistoryService {
    public static class Message {
        public final String role; // user|bot
        public final String text;
        public final Instant at;
        public Message(String role, String text) {
            this.role = role; this.text = text; this.at = Instant.now();
        }
    }

    public static class PendingCreate {
        public final Map<String, String> entities = new HashMap<>();
        public String awaiting; // which field to ask next: type|level|category|recipient|message
    }

    private final Map<String, Deque<Message>> perUser = new ConcurrentHashMap<>();
    private final Map<String, PendingCreate> pendingCreate = new ConcurrentHashMap<>();

    public void append(String userEmail, String role, String text) {
        perUser.computeIfAbsent(userEmail, k -> new ArrayDeque<>()).addLast(new Message(role, text));
        // TODO: persist to DB/file if needed
    }

    public List<Message> history(String userEmail) {
        return new ArrayList<>(perUser.getOrDefault(userEmail, new ArrayDeque<>()));
    }

    public PendingCreate getPendingCreate(String userEmail) {
        return pendingCreate.get(userEmail);
    }

    public void setPendingCreate(String userEmail, PendingCreate pc) {
        if (pc == null) pendingCreate.remove(userEmail); else pendingCreate.put(userEmail, pc);
    }
}
