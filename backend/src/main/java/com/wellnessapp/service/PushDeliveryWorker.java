package com.wellnessapp.service;

import com.wellnessapp.entity.*;
import com.wellnessapp.repository.*;
import tools.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;

@lombok.extern.slf4j.Slf4j
@Service @RequiredArgsConstructor
public class PushDeliveryWorker {
    private final PushDeliveryRepository deliveries;
    private final MealRepository meals;
    private final MissedEventRepository missed;
    private final PlanItemCompletionRepository completions;
    private final PlanItemRepository planItems;
    private final UserRepository users;
    private final PushQueueService queue;
    private final ExpoPushClient expo;
    private final WebPushClient web;
    private final Clock clock;
    private final ZoneId applicationZoneId;
    private final PlatformTransactionManager transactions;
    private final jakarta.persistence.EntityManager entityManager;

    private record Claim(Long id, UUID token, Instant expiresAt, String receiptId,
                         Map<String, Object> message, PushDevice webDevice) {}


    private boolean valid(PushDelivery d, PushQueueService.Settings settings) {
        var device = d.getDevice(); var event = d.getNotification();
        if (!device.isEnabled() || !device.getRegistrationId().equals(d.getRegistrationId()) ||
                !device.getUser().getId().equals(event.getUser().getId()) || event.getUser().getStatus() != User.Status.ACTIVE ||
                !settings.enabled()) return false;
        String key = event.getSourceKey();
        try {
            if (d.getKind() == PushDelivery.Kind.MEAL) {
                return key != null && key.startsWith("meal-") && meals.findById(Long.parseLong(key.split("-")[1]))
                        .map(m -> {
                            Instant due = m.getMealDate().atTime(m.getMealTime()).atZone(applicationZoneId).toInstant();
                            return !m.isConsumed() && clock.instant().isBefore(due)
                                    && event.getScheduledAt().equals(due.minusSeconds(300));
                        }).orElse(false);
            }
            if (d.getKind() == PushDelivery.Kind.HABIT) {
                if (key == null || !key.startsWith("habit-reminder-")) return false;
                String[] parts = key.substring("habit-reminder-".length()).split("-");
                Long itemId = Long.parseLong(parts[0]);
                LocalDate date = LocalDate.parse(String.join("-", Arrays.copyOfRange(parts, 1, 4)));
                return planItems.findById(itemId).map(item -> {
                    Instant due = date.atTime(item.getScheduledTime()).atZone(applicationZoneId).toInstant();
                    return clock.instant().isBefore(due)
                            && event.getScheduledAt().equals(due.minusSeconds(300))
                            && !completions.existsByPlanItemIdAndUserIdAndCompletedDate(itemId, event.getUser().getId(), date);
                }).orElse(false);
            }
            if (d.getKind() == PushDelivery.Kind.NUDGE) {
                if (key != null && (key.startsWith("hydration-club-") || key.startsWith("care-nudge-")
                        || key.startsWith("coach-nudge-") || key.startsWith("member-nudge-"))) return true;
                return key != null && key.startsWith("nudge-") && missed.findById(Long.parseLong(key.substring(6).split("-")[0]))
                        .map(m -> !m.isResolved()).orElse(false);
            }
            if (d.getKind() == PushDelivery.Kind.SIGNUP) {
                return key != null && key.startsWith("signup-") && users.findById(Long.parseLong(key.split("-")[1]))
                        .map(u -> u.getStatus() == User.Status.PENDING).orElse(false);
            }
            if (d.getKind() == PushDelivery.Kind.DEADLINE) {
                if (key == null) return false;
                String prefix = key.startsWith("member-deadline-") ? "member-deadline-" : "deadline-";
                if (!key.startsWith(prefix)) return false;
                return missed.findById(Long.parseLong(key.substring(prefix.length()).split("-")[0]))
                        .map(m -> !m.isResolved() && (prefix.equals("deadline-") || m.getUser().getId().equals(event.getUser().getId()))
                                && deadlineStillNeeded(m)).orElse(false);
            }
        } catch (NumberFormatException ignored) { return false; }
        return true;
    }

    private boolean deadlineStillNeeded(MissedEvent event) {
        String source = event.getSourceKey() == null ? "" : event.getSourceKey();
        if (source.matches("meal-\\d+")) return meals.findById(Long.parseLong(source.substring(5)))
                .map(meal -> !meal.isConsumed() && meal.getUser().getId().equals(event.getUser().getId())
                        && meal.getMealDate().atTime(meal.getMealTime()).atZone(applicationZoneId).toInstant().equals(event.getMissedAt()))
                .orElse(false);
        if (source.matches("habit-\\d+-\\d{4}-\\d{2}-\\d{2}")) {
            int end = source.indexOf('-', 6);
            Long id = Long.parseLong(source.substring(6, end));
            var date = LocalDate.parse(source.substring(end + 1));
            return planItems.findById(id).map(item -> item.getPlan().isActive()
                    && date.atTime(item.getScheduledTime()).atZone(applicationZoneId).toInstant().equals(event.getMissedAt())
                    && !completions.existsByPlanItemIdAndUserIdAndCompletedDate(id, event.getUser().getId(), date)).orElse(false);
        }
        return true;
    }
    private Map<String, Object> message(PushDelivery d, PushQueueService.Settings settings) {
        var event = d.getNotification();
        boolean customSound = settings.customSound();
        String channel = Set.of(PushDelivery.Kind.MEAL, PushDelivery.Kind.HABIT).contains(d.getKind())
                ? "meal-reminders" : "coach-nudges";
        boolean personalisedReminder = Set.of(PushDelivery.Kind.MEAL, PushDelivery.Kind.HABIT, PushDelivery.Kind.NUDGE, PushDelivery.Kind.DEADLINE).contains(d.getKind());
        boolean adminOperationalAlert = event.getUser().getRole() == User.Role.ADMIN
                && Set.of(PushDelivery.Kind.SIGNUP, PushDelivery.Kind.DEADLINE, PushDelivery.Kind.DIGEST,
                        PushDelivery.Kind.MEAL_POST, PushDelivery.Kind.ACTIVITY).contains(d.getKind());
        String title = personalisedReminder || adminOperationalAlert ? event.getTitle() : "Mr_Care";
        String body = personalisedReminder || adminOperationalAlert ? event.getBody() : switch (d.getKind()) {
            case TEST -> "Phone notifications are connected.";
            case SIGNUP -> "A new membership request is ready to review.";
            case DEADLINE -> "Your scheduled check-in is overdue. Open your timeline to review.";
            case DIGEST -> "Your morning club summary is ready.";
            case MEAL_POST, ACTIVITY -> "A member has a new check-in. Open your admin inbox.";
            case PLAN, ACCESS, APPROVAL -> "Your account has an update from your coach. Open Mr_Care to review.";
            default -> "You have a reminder. Open Mr_Care to review it.";
        };
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("to", d.getDevice().getExpoToken()); message.put("title", title); message.put("body", body);
        message.put("sound", customSound ? "main_theme_alert.wav" : "default");
        message.put("priority", "high"); message.put("badge", 1);
        // Expo is an at-least-once transport. A stable event key makes Android
        // replace an already displayed duplicate and makes Android/iOS coalesce
        // a repeated provider delivery while keeping different reminders intact.
        String dedupeKey = "mr-care-" + event.getId();
        message.put("collapseId", dedupeKey);
        message.put("tag", dedupeKey);
        message.put("channelId", customSound ? channel + "-theme-v2" : channel + "-default-v1");
        message.put("ttl", Math.max(1, Duration.between(clock.instant(), d.getExpiresAt()).getSeconds()));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("notificationId", d.getNotification().getId().toString());
        data.put("userId", d.getNotification().getUser().getId().toString());
        data.put("kind", d.getKind().name());
        data.put("customSound", customSound);
        notificationTarget(d).ifPresent(target -> data.put("targetId", target));
        message.put("data", data);
        return message;
    }

    private Optional<String> notificationTarget(PushDelivery delivery) {
        String key = delivery.getNotification().getSourceKey();
        if (key == null) return Optional.empty();
        try {
            if (delivery.getKind() == PushDelivery.Kind.MEAL && key.startsWith("meal-")) {
                return Optional.of(key.substring(5).split("-")[0]);
            }
            if (delivery.getKind() == PushDelivery.Kind.HABIT && key.startsWith("habit-reminder-")) {
                return Optional.of(key.substring("habit-reminder-".length()).split("-")[0]);
            }
        } catch (RuntimeException ignored) { }
        return Optional.empty();
    }
    private void fail(PushDelivery d, String code, boolean retryable) {
        // Only persist known error codes, never raw provider bodies (which may contain tokens).
        d.setLastError(code);
        if (retryable && d.getAttempts() < 5 && clock.instant().isBefore(d.getExpiresAt())) {
            d.setStatus(PushDelivery.Status.QUEUED);
            d.setNextAttemptAt(clock.instant().plusSeconds(Math.min(900, 30L << Math.min(5, d.getAttempts()))));
        } else d.setStatus(PushDelivery.Status.FAILED);
    }
    private void result(PushDelivery d, JsonNode result, boolean receipt) {
        if ("ok".equals(result.path("status").asText())) {
            if (receipt) { d.setStatus(PushDelivery.Status.DELIVERED); d.setLastError(null); }
            else if (!result.path("id").asText().isBlank()) {
                d.setAcceptedAt(clock.instant());
                d.setReceiptId(result.path("id").asText()); d.setStatus(PushDelivery.Status.RECEIPT);
                d.setNextAttemptAt(clock.instant().plusSeconds(900)); d.setLastError(null);
            } else fail(d, "InvalidTicket", false);
            return;
        }
        String code = result.path("details").path("error").asText();
        if ("DeviceNotRegistered".equals(code)) {
            // A late receipt must not disable a token that has since been registered by another session.
            disableDevice(d);
            fail(d, code, false);
        } else if ("MessageRateExceeded".equals(code)) fail(d, code, true);
        else if (Set.of("MessageTooBig", "MismatchSenderId", "InvalidCredentials").contains(code)) fail(d, code, false);
        else fail(d, "ProviderError", false);
    }
    public void sendExpoPending() {
        var claims = claim(PushDevice.Provider.EXPO, PushDelivery.Status.QUEUED, 25);
        if (claims.isEmpty()) return;
        JsonNode tickets;
        try {
            tickets = expo.send(claims.stream().map(Claim::message).toList());
            if (!tickets.isArray() || tickets.size() != claims.size()) throw new ExpoPushClient.ProviderException(false);
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            boolean retry = !(error instanceof ExpoPushClient.ProviderException provider) || provider.retryable;
            for (var claim : claims) finish(claim, row -> fail(row, retry ? "TransportError" : "ProviderRejected", retry));
            return;
        }
        for (int i = 0; i < claims.size(); i++) {
            var ticket = tickets.get(i);
            finish(claims.get(i), row -> result(row, ticket, false));
        }
    }

    public void sendWebPending() {
        if (!web.available()) return;
        for (var claim : claim(PushDevice.Provider.WEB, PushDelivery.Status.QUEUED, 5)) {
            if (Thread.currentThread().isInterrupted()) return;
            sendWeb(claim);
        }
    }

    @SuppressWarnings("unchecked")
    private void sendWeb(Claim claim) {
        int status;
        try {
            var message = claim.message();
            var data = new LinkedHashMap<>((Map<String, Object>) message.get("data"));
            data.put("registrationId", claim.webDevice().getRegistrationId());
            status = web.send(claim.webDevice(), Map.of("title", message.get("title"), "body", message.get("body"), "data", data),
                    (int) Math.max(1, Duration.between(clock.instant(), claim.expiresAt()).getSeconds()));
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            finish(claim, row -> fail(row, "WebTransportError", true));
            return;
        }
        finish(claim, row -> {
            if (status >= 200 && status < 300) {
                row.setStatus(PushDelivery.Status.DELIVERED);
                row.setAcceptedAt(clock.instant());
                row.setLastError(null);
            } else if (status == 404 || status == 410) {
                disableDevice(row);
                fail(row, "DeviceNotRegistered", false);
            } else fail(row, "WebProviderRejected", status == 429 || status >= 500);
        });
    }

    public void checkReceipts() {
        var claims = claim(PushDevice.Provider.EXPO, PushDelivery.Status.RECEIPT, 25);
        if (claims.isEmpty()) return;
        JsonNode receipts;
        try {
            receipts = expo.receipts(claims.stream().map(Claim::receiptId).toList());
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            for (var claim : claims) finish(claim, this::waitForReceipt);
            return;
        }
        for (var claim : claims) finish(claim, row -> {
            var receipt = receipts.path(claim.receiptId());
            if (receipt.isMissingNode()) waitForReceipt(row);
            else result(row, receipt, true);
        });
    }

    private List<Claim> claim(PushDevice.Provider provider, PushDelivery.Status status, int batchSize) {
        return new TransactionTemplate(transactions).execute(transaction -> {
            var rows = lockedBatch(provider, status, batchSize);
            if (rows.isEmpty()) return List.of();
            boolean sending = status == PushDelivery.Status.QUEUED;
            var settings = sending
                    ? queue.settingsFor(rows.stream().map(row -> row.getNotification().getUser().getId()).distinct().toList())
                    : Map.<Long, PushQueueService.Settings>of();
            var claims = new ArrayList<Claim>();
            for (var row : rows) {
                var preference = settings.getOrDefault(row.getNotification().getUser().getId(), PushQueueService.DEFAULT_SETTINGS);
                if (sending && (!clock.instant().isBefore(row.getExpiresAt()) || !valid(row, preference))) {
                    row.setStatus(PushDelivery.Status.CANCELLED);
                    row.setClaimToken(null);
                    row.setLeaseUntil(null);
                    continue;
                }
                if (sending && row.getAttempts() >= 5) {
                    fail(row, "AttemptsExhausted", false);
                    row.setClaimToken(null);
                    row.setLeaseUntil(null);
                    continue;
                }
                if (sending) {
                    row.setAttempts(row.getAttempts() + 1);
                    row.setLastAttemptAt(clock.instant());
                }
                UUID token = UUID.randomUUID();
                row.setClaimToken(token);
                row.setLeaseUntil(clock.instant().plusSeconds(120));
                claims.add(new Claim(row.getId(), token, row.getExpiresAt(), row.getReceiptId(),
                        sending ? message(row, preference) : Map.of(),
                        provider == PushDevice.Provider.WEB ? row.getDevice() : null));
            }
            return claims;
        });
    }

    private void finish(Claim claim, java.util.function.Consumer<PushDelivery> update) {
        new TransactionTemplate(transactions).executeWithoutResult(transaction ->
            deliveries.lockClaim(claim.id(), claim.token()).flatMap(deliveries::findById).ifPresent(row -> {
                update.accept(row);
                row.setClaimToken(null);
                row.setLeaseUntil(null);
            }));
    }

    private void disableDevice(PushDelivery delivery) {
        PushDevice device = delivery.getDevice();
        entityManager.flush();
        entityManager.refresh(device, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (device.getRegistrationId().equals(delivery.getRegistrationId())) device.setEnabled(false);
    }

    private List<PushDelivery> lockedBatch(PushDevice.Provider provider, PushDelivery.Status status, int limit) {
        var ids = deliveries.lockReadyIds(provider.name(), status.name(), clock.instant(), limit);
        return ids.isEmpty() ? List.of() : deliveries.findByIdInOrderByNextAttemptAtAscIdAsc(ids);
    }
    private void waitForReceipt(PushDelivery d) {
        if (clock.instant().isAfter(d.getExpiresAt().plusSeconds(86400))) {
            d.setStatus(PushDelivery.Status.FAILED); d.setLastError("ReceiptUnavailable");
        } else d.setNextAttemptAt(clock.instant().plusSeconds(900));
    }
}
