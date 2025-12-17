package org.example.service;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class NLPServiceTest {

    @Test
    void parsesSenderSelfForIHaveSent() {
        NLPService nlp = new NLPService();
        Map<String, Object> res = nlp.parse("list all the recognitions i have sent");
        assertEquals("show", res.get("intent"));
        @SuppressWarnings("unchecked") Map<String, String> e = (Map<String, String>) res.get("entities");
        assertNotNull(e);
        assertEquals("true", e.get("senderSelf"));
        assertFalse(e.containsKey("recipientName"), "should not infer recipientName for generic query");
    }

    @Test
    void createAwardToNameWithShortCategory() {
        NLPService nlp = new NLPService();
        Map<String, Object> res = nlp.parse("send a gold award to david brown for innovation");
        assertEquals("create", res.get("intent"));
        @SuppressWarnings("unchecked") Map<String, String> e = (Map<String, String>) res.get("entities");
        assertEquals("Gold", e.get("level"));
        assertEquals("Award", e.get("type"));
        assertEquals("David Brown", e.get("recipientName"));
        assertEquals("Innovation", e.get("category"));
        assertFalse(e.containsKey("message"));
    }

    @Test
    void listAllEmployeesParsesAsEmployeesObject() {
        NLPService nlp = new NLPService();
        Map<String, Object> res = nlp.parse("list all the employees");
        assertEquals("show", res.get("intent"));
        @SuppressWarnings("unchecked") Map<String, String> e = (Map<String, String>) res.get("entities");
        assertEquals("employees", e.get("object"));
        assertEquals("true", e.get("everyone"));
    }

    @Test
    void listEmployeesUnderSpecificManager() {
        NLPService nlp = new NLPService();
        Map<String, Object> res = nlp.parse("all the employees under David Brown");
        assertEquals("show", res.get("intent"));
        @SuppressWarnings("unchecked") Map<String, String> e = (Map<String, String>) res.get("entities");
        assertEquals("employees", e.get("object"));
        assertEquals("David Brown", e.get("managerName"));
    }

    @Test
    void listEmployeesUnderMe() {
        NLPService nlp = new NLPService();
        Map<String, Object> res = nlp.parse("all the employees under me");
        assertEquals("show", res.get("intent"));
        @SuppressWarnings("unchecked") Map<String, String> e = (Map<String, String>) res.get("entities");
        assertEquals("employees", e.get("object"));
        assertEquals("true", e.get("managerSelf"));
    }

    @Test
    void listAllTeamleadsAndManagers() {
        NLPService nlp = new NLPService();
        Map<String, Object> res1 = nlp.parse("all the teamleads");
        @SuppressWarnings("unchecked") Map<String, String> e1 = (Map<String, String>) res1.get("entities");
        assertEquals("employees", e1.get("object"));
        assertEquals("teamlead", e1.get("roleFilter"));

        Map<String, Object> res2 = nlp.parse("all the managers");
        @SuppressWarnings("unchecked") Map<String, String> e2 = (Map<String, String>) res2.get("entities");
        assertEquals("employees", e2.get("object"));
        assertEquals("manager", e2.get("roleFilter"));
    }
}
