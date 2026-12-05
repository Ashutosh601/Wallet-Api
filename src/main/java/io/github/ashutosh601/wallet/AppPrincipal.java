package io.github.ashutosh601.wallet;

import java.util.UUID;

public record AppPrincipal(UUID userId,String email,String role) { }
