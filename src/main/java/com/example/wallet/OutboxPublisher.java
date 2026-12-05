package com.example.wallet;

import java.util.UUID;

public interface OutboxPublisher { void publish(UUID eventId,UUID aggregateId,String eventType,String payload) throws Exception; }
