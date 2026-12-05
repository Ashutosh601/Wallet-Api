package io.github.ashutosh601.wallet;

public interface LoginRateLimiter { boolean allow(String key); }
