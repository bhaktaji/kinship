-- One RSVP reminder per user per occurrence, even if the scheduler overlaps.
CREATE UNIQUE INDEX notifications_reminder_unique
  ON notifications (user_id, entity_id)
  WHERE type = 'RSVP_REMINDER';
