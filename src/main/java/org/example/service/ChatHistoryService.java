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

    private final Map<String, Deque<Message>> perUser = new ConcurrentHashMap<>();

    public void append(String userEmail, String role, String text) {
        perUser.computeIfAbsent(userEmail, k -> new ArrayDeque<>()).addLast(new Message(role, text));
        // TODO: persist to DB/file if needed
    }

    public List<Message> history(String userEmail) {
        return new ArrayList<>(perUser.getOrDefault(userEmail, new ArrayDeque<>()));
    }
}

