package dev.wallet.account;

import java.time.Instant;
import java.util.UUID;

record Account(UUID id, UUID ownerId, String name, long balancePaise, Instant createdAt) {

}
