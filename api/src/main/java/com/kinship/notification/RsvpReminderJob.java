package com.kinship.notification;

import com.kinship.event.EventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Reminds attendees roughly a day before their occurrence. The unique partial
 * index on (user_id, entity_id) makes repeated runs idempotent.
 */
@Component
public class RsvpReminderJob {

    private static final Logger log = LoggerFactory.getLogger(RsvpReminderJob.class);

    private final EventRepository events;
    private final NotificationService notifications;

    public RsvpReminderJob(EventRepository events, NotificationService notifications) {
        this.events = events;
        this.notifications = notifications;
    }

    @Scheduled(cron = "${app.reminders.cron:0 */15 * * * *}")
    @Transactional
    public void remindUpcoming() {
        Instant now = Instant.now();
        var due = events.eventsStartingBetween(now.plus(23, ChronoUnit.HOURS), now.plus(25, ChronoUnit.HOURS));
        int sent = 0;
        for (EventRepository.ReminderRow event : due) {
            for (UUID userId : events.goingUserIds(event.id())) {
                notifications.notifyReminder(userId, event.id(), event.title(), event.groupName());
                sent++;
            }
        }
        if (sent > 0) {
            log.info("rsvp_reminders_dispatched count={} events={}", sent, due.size());
        }
    }
}
