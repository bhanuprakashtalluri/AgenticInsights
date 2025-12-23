package org.example.util;

import org.example.repository.EmployeeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.text.Normalizer;
import java.util.Locale;

@Component
public class EmployeeUtils {
    private final EmployeeRepository employeeRepository;

    @Autowired
    public EmployeeUtils(EmployeeRepository employeeRepository) {
        this.employeeRepository = employeeRepository;
    }

    public String generateUniqueEmail(String firstName, String lastName, String companyDomain) {
        String base = normalize(firstName) + "." + normalize(lastName);
        String email = base + "@" + companyDomain;
        int suffix = 0;
        String candidate = email;
        while (employeeRepository.findByEmail(candidate).isPresent()) {
            suffix++;
            candidate = base + suffix + "@" + companyDomain;
        }
        return candidate;
    }

    private String normalize(String input) {
        if (input == null) return "";
        // Remove accents, non-ASCII, and non-alphanumeric, then lowercase
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFD)
                .replaceAll("[^\\p{ASCII}]", "")
                .replaceAll("[^a-zA-Z0-9]", "")
                .toLowerCase(Locale.ROOT);
        return normalized;
    }
}
