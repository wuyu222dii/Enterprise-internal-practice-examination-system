package com.examsystem.modules.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
@Profile("test")
public class InMemorySessionService extends SessionService {

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, java.util.Set<String>> employeeSessions = new ConcurrentHashMap<>();

    public InMemorySessionService() {
        super(null, 1);
    }

    @Override
    public void storeSession(String token, Session session) {
        sessions.put(token, session);
        employeeSessions.computeIfAbsent(session.employeeId(), k -> ConcurrentHashMap.newKeySet()).add(token);
    }

    @Override
    public Optional<Session> getSession(String token) {
        return Optional.ofNullable(sessions.get(token));
    }

    @Override
    public void invalidateSession(String token) {
        Optional<String> employeeId = getSession(token).map(Session::employeeId);
        sessions.remove(token);
        employeeId.ifPresent(id -> {
            java.util.Set<String> tokens = employeeSessions.get(id);
            if (tokens != null) {
                tokens.remove(token);
            }
        });
    }

    @Override
    protected java.util.Set<String> tokensFor(String employeeId) {
        return java.util.Set.copyOf(employeeSessions.getOrDefault(employeeId, java.util.Set.of()));
    }

    @Override
    public void invalidateAllSessions(String employeeId) {
        java.util.Set<String> tokens = employeeSessions.get(employeeId);
        if (tokens != null) {
            for (String token : java.util.Set.copyOf(tokens)) {
                sessions.remove(token);
            }
        }
        employeeSessions.remove(employeeId);
    }
}
