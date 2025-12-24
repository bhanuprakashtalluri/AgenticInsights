package org.example.service;

import org.example.model.Employee;

import java.util.List;
import java.util.Objects;

public final class EmployeeQueryService {
    private EmployeeQueryService() {}

    public static List<Employee> filter(List<Employee> src,
                                        String role,
                                        Long managerId,
                                        Long unitId,
                                        String name) {
        if (src == null || src.isEmpty()) return List.of();
        List<Employee> list = src;
        if (role != null && !role.isBlank() && !role.equalsIgnoreCase("all")) {
            String r = role.toLowerCase();
            list = list.stream().filter(e -> e.getRole() != null && e.getRole().toLowerCase().contains(r)).toList();
        }
        if (managerId != null) list = list.stream().filter(e -> Objects.equals(e.getManagerId(), managerId)).toList();
        if (unitId != null) list = list.stream().filter(e -> Objects.equals(e.getUnitId(), unitId)).toList();
        if (name != null && !name.isBlank() && !name.equalsIgnoreCase("all")) {
            String n = name.toLowerCase();
            list = list.stream().filter(e ->
                (e.getFirstName()!=null && e.getFirstName().toLowerCase().contains(n)) ||
                (e.getLastName()!=null && e.getLastName().toLowerCase().contains(n))
            ).toList();
        }
        return list;
    }
}
