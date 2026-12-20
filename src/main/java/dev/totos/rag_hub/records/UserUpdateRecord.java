package dev.totos.rag_hub.records;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
public record UserUpdateRecord(
        @Email(message = "Invalid email format")
        String email,

        @Size(min = 3, max = 50, message = "Username must be between 3 and 50 characters")
        String username
) {
}
