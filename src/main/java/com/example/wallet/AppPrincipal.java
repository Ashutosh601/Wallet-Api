package com.example.wallet;

import java.util.UUID;

public record AppPrincipal(UUID userId,String email,String role) { }
