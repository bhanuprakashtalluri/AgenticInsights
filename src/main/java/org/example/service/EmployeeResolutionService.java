package org.example.service;

import org.example.model.Employee;
import org.example.repository.EmployeeRepository;

import java.util.*;

public class EmployeeResolutionService {
    private final EmployeeRepository employeeRepository;

    public EmployeeResolutionService(EmployeeRepository employeeRepository) {
        this.employeeRepository = employeeRepository;
    }

    /**
     * Resolve an employee by name or email.
     * Order: exact email -> exact first+last -> inferred email (first.last@company.com) -> fuzzy by last name with Levenshtein <= 2 and first name containment.
     * Optional filters: must be in unit, and must have role in allowedRolesLower (case-insensitive).
     */
    public Optional<Employee> resolveEmployee(String nameOrEmail, Long mustBeInUnitId, Set<String> allowedRolesLower) {
        if (nameOrEmail == null || nameOrEmail.isBlank()) return Optional.empty();
        String v = nameOrEmail.trim();
        // 1) Exact email
        if (v.contains("@")) {
            Optional<Employee> byEmail = employeeRepository.findByEmail(v.toLowerCase());
            return filterByUnitAndRole(byEmail, mustBeInUnitId, allowedRolesLower);
        }
        // 2) Try first + last
        String[] parts = v.split("\\s+");
        if (parts.length >= 2) {
            String first = parts[0];
            String last = parts[parts.length - 1];
            Optional<Employee> byName = employeeRepository.findByFirstNameAndLastName(first, last);
            Optional<Employee> fit = filterByUnitAndRole(byName, mustBeInUnitId, allowedRolesLower);
            if (fit.isPresent()) return fit;
            // 3) Inferred email
            String inferred = (first + "." + last + "@company.com").toLowerCase();
            Optional<Employee> byInferred = employeeRepository.findByEmail(inferred);
            fit = filterByUnitAndRole(byInferred, mustBeInUnitId, allowedRolesLower);
            if (fit.isPresent()) return fit;
            // 4) Fuzzy
            List<Employee> all = employeeRepository.findAll();
            int bestScore = Integer.MAX_VALUE; Employee best = null;
            for (Employee e : all) {
                String ef = Optional.ofNullable(e.getFirstName()).orElse("");
                String el = Optional.ofNullable(e.getLastName()).orElse("");
                boolean firstClose = ef.toLowerCase().contains(first.toLowerCase());
                int dist = levenshteinDistance(el.toLowerCase(), last.toLowerCase());
                boolean unitOk = (mustBeInUnitId == null) || Objects.equals(e.getUnitId(), mustBeInUnitId);
                boolean roleOk = (allowedRolesLower == null) || allowedRolesLower.isEmpty() || allowedRolesLower.contains(Optional.ofNullable(e.getRole()).orElse("employee").toLowerCase());
                if (firstClose && dist <= 2 && unitOk && roleOk && dist < bestScore) {
                    bestScore = dist; best = e;
                }
            }
            return Optional.ofNullable(best);
        }
        // 5) Single token: attempt email inference from single token (remove spaces)
        String candidateEmail = v.toLowerCase().replaceAll("\\s+", "") + "@company.com";
        Optional<Employee> byEmailLocal = employeeRepository.findByEmail(candidateEmail);
        return filterByUnitAndRole(byEmailLocal, mustBeInUnitId, allowedRolesLower);
    }

    /**
     * Resolve a manager; wraps resolveEmployee and restricts roles to manager/teamlead/admin.
     */
    public Optional<Employee> resolveManager(String nameOrEmail, Long unitHint) {
        Set<String> allowed = new HashSet<>(Arrays.asList("manager","teamlead","admin"));
        return resolveEmployee(nameOrEmail, unitHint, allowed);
    }

    private Optional<Employee> filterByUnitAndRole(Optional<Employee> candidate, Long mustBeInUnitId, Set<String> allowedRolesLower) {
        if (candidate.isEmpty()) return Optional.empty();
        Employee e = candidate.get();
        boolean unitOk = (mustBeInUnitId == null) || Objects.equals(e.getUnitId(), mustBeInUnitId);
        boolean roleOk = (allowedRolesLower == null) || allowedRolesLower.isEmpty() || allowedRolesLower.contains(Optional.ofNullable(e.getRole()).orElse("employee").toLowerCase());
        return (unitOk && roleOk) ? candidate : Optional.empty();
    }

    // Small utility for fuzzy matching
    private static int levenshteinDistance(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        int[] costs = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) costs[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int prev = costs[0];
            costs[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int temp = costs[j];
                int cost = (a.charAt(i - 1) == b.charAt(j - 1)) ? prev : (prev + 1);
                cost = Math.min(cost, Math.min(costs[j] + 1, costs[j - 1] + 1));
                costs[j] = cost;
                prev = temp;
            }
        }
        return costs[b.length()];
    }
}
