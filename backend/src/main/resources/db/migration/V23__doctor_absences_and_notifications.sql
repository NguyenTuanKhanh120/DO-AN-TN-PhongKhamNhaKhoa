CREATE TABLE doctor_absences (
    id UUID PRIMARY KEY,
    doctor_id UUID NOT NULL REFERENCES doctors(id),
    absence_date DATE NOT NULL,
    session session_enum NOT NULL,
    reason TEXT NOT NULL CHECK (length(trim(reason)) BETWEEN 1 AND 1000),
    created_by UUID NOT NULL REFERENCES users(id),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_doctor_absence_session UNIQUE (doctor_id, absence_date, session)
);

CREATE TABLE notifications (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id),
    appointment_id UUID NOT NULL REFERENCES appointments(id),
    absence_id UUID NOT NULL REFERENCES doctor_absences(id),
    title VARCHAR(255) NOT NULL,
    content TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    read_at TIMESTAMPTZ,
    CONSTRAINT ux_notification_absence_appointment UNIQUE (absence_id, appointment_id)
);

CREATE INDEX ix_notifications_user_created ON notifications(user_id, created_at DESC);
CREATE INDEX ix_notifications_unread ON notifications(user_id) WHERE read_at IS NULL;
